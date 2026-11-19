package com.julianrottenberg.verbatide

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.concurrent.thread

/**
 * Dictation service: the floating bubble, recording, transcription, cleanup
 * and insertion into the focused field of whatever app is in front.
 *
 * Collaborators: [BubbleView] draws the button, [AudioCapture] records,
 * [TextInjector] captures the target field at stop and inserts into it.
 * This class is the state machine and the provider pipeline.
 */
class WhisperAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: WhisperAccessibilityService? = null
            private set
        private const val TAG = "Verbatide"
        private const val SAMPLE_RATE = AudioCapture.SAMPLE_RATE

        // Settings keys owned by the service.
        const val KEY_LOCAL_CLOUD_FALLBACK = "local_cloud_fallback"
        const val KEY_KEEP_CLIPBOARD = "keep_clipboard_copy"
        const val KEY_HAPTICS = "bubble_haptics"

        /** Longest recording: what fits the 25 MB upload cap (~13.6 minutes). */
        const val MAX_PCM_BYTES = TranscriberClient.MAX_WAV_BYTES - 44
        private const val WARN_BEFORE_LIMIT_MS = 30_000L


        /** True while an on-device model is loaded and ready. */
        val localModelReady: Boolean get() = LocalEngine.ready
    }

    enum class State { IDLE, RECORDING, TRANSCRIBING }

    /** What dictation is doing now; the Quick Settings tile shows it. */
    val currentState: State get() = state

    @Volatile
    private var state = State.IDLE
        set(value) {
            val changed = field != value
            field = value
            if (changed) DictationTileService.refresh(this)
            handler.post {
                overlay?.mode =
                    when (value) {
                        State.IDLE -> BubbleView.Mode.IDLE
                        State.RECORDING -> BubbleView.Mode.RECORDING
                        State.TRANSCRIBING -> BubbleView.Mode.WORKING
                    }
                updateBubbleVisibility()
                // Back to idle: focus may have moved while we were busy.
                if (value == State.IDLE) focusTracker?.schedule()
            }
        }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var injector: TextInjector

    private var overlay: BubbleOverlay? = null
    private var focusTracker: FocusTracker? = null

    @Volatile private var capture: AudioCapture? = null
    private var recordingStartedAt = 0L

    /**
     * Bumped by every new dictation and by cancellation. Each pipeline stage
     * receives the token it started with and drops itself when it no longer
     * matches, so a late response from a cancelled attempt never inserts text.
     * The token is passed down explicitly: re-reading it at each fallback hop
     * would let a hop that starts after a cancel adopt the new value.
     */
    @Volatile private var attemptToken = 0L

    /** Audio kept for this dictation, if the user opted in, and the history entry that takes it over. */
    private val recording by lazy { PendingRecording(this) }

    /** This dictation's running STT or cleanup chain; cancelling it never touches a benchmark's or redo's calls. */
    @Volatile private var chainRun: Cancellable? = null

    /** The field captured when recording stopped; the only place text may go. */
    @Volatile private var pendingTarget: TextInjector.Target? = null


    private val recordingTicker =
        object : Runnable {
            override fun run() {
                if (state != State.RECORDING) return
                val ms = capture?.capturedMs ?: 0L
                val left = MAX_PCM_BYTES.toLong() * 1000 / AudioCapture.BYTES_PER_SECOND - ms
                val text =
                    if (left <= WARN_BEFORE_LIMIT_MS) {
                        getString(R.string.service_ticker_time_left, clock(ms), left / 1000)
                    } else {
                        getString(R.string.service_ticker_recording, clock(ms))
                    }
                showFeedback(text, durationMs = 0, announce = false)
                handler.postDelayed(this, 500)
            }
        }

    private val buttonCallback =
        object : AccessibilityButtonController.AccessibilityButtonCallback() {
            override fun onClicked(controller: AccessibilityButtonController) {
                toggleFromShortcut()
            }
        }

    override fun onServiceConnected() {
        instance = this
        injector = TextInjector(this)
        PostProcessor.migrateLegacyDefaultPrompt(this)
        LogStore.attach(this)
        overlay =
            BubbleOverlay(
                service = this,
                prefs = prefs(),
                onTap = ::onTap,
                onDiscard = ::discardRecording,
                canDiscard = { state == State.RECORDING },
            ).also { it.attach() }
        focusTracker = FocusTracker(this) { focused -> updateBubbleVisibility(focused) }.also { it.schedule() }
        // The accessibility button / shortcut toggles dictation without the
        // bubble: an entry point for TalkBack, Switch Access and one-handed use.
        runCatching { accessibilityButtonController.registerAccessibilityButtonCallback(buttonCallback) }
        // Recordings no history entry refers to (from an older version, or a
        // crash between saving the audio and writing the entry) are removed.
        thread(name = "verbatide-history") { RecordingStore.sweepOrphans(this) }
        // Load early in on-device mode so the first dictation is fast; the
        // engine releases it again after a while without use.
        if (prefs().getBoolean("use_local", true)) thread(name = "verbatide-model") { LocalEngine.ensureLoaded(this) }
        // The overlay service, not the settings screen, is what runs day to
        // day, so the daily usage probe hangs off it.
        QuotaChecker.maybeCheckDaily(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val tracker = focusTracker ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            -> tracker.schedule(30)

            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                tracker.schedule(30)
                // The hierarchy is often not populated yet when the window
                // changes: re-check shortly after so the bubble appears once
                // the input node exists.
                tracker.scheduleLater(300, 1000)
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> tracker.schedule(150)

            // Other types aren't requested (accessibility_service_config.xml).
            else -> Unit
        }
    }

    /**
     * The bubble shows only while a non-password text field has focus, or
     * while recording/transcribing (when it must stay reachable wherever focus
     * moved). Otherwise it is hidden so it never floats over unrelated apps.
     * Focus is tracked off the main thread by [FocusTracker].
     */
    private fun updateBubbleVisibility(fieldFocused: Boolean = focusTracker?.focused ?: false) {
        val o = overlay ?: return
        o.visible = state != State.IDLE || fieldFocused
    }

    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rotation or a fold changes the screen size: put the bubble back on
        // its side at the same relative height, inside the new bounds.
        handler.post { overlay?.onScreenChanged() }
    }

    override fun onDestroy() {
        instance = null
        // A destroyed service must not keep the mic open or insert a late
        // response into another app.
        attemptToken++
        handler.removeCallbacksAndMessages(null)
        capture?.discard()
        capture = null
        recording.discard()
        pendingTarget = null
        chainRun?.cancel()
        chainRun = null
        runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(buttonCallback) }
        focusTracker?.quit()
        focusTracker = null
        overlay?.detach()
        overlay = null
        // Off the main thread: release() waits for a running decode, and
        // blocking onDestroy on it could freeze the UI (ANR).
        thread(name = "verbatide-model") { LocalEngine.release() }
        super.onDestroy()
    }

    /** Reload the local model (called from settings when the model changes). */
    fun reloadModel() {
        thread(name = "verbatide-model") { LocalEngine.reload(this) }
    }

    /** Posts to the main thread: callers include worker threads. */
    private fun showFeedback(
        text: String,
        durationMs: Long = 2500,
        announce: Boolean = true,
    ) {
        handler.post { overlay?.showMessage(text, durationMs, announce) }
    }

    private fun haptic(confirm: Boolean) {
        handler.post { overlay?.haptic(confirm) }
    }

    // --- State machine ---

    private fun onTap() {
        when (state) {
            State.IDLE -> startRecording()
            State.RECORDING -> stopAndTranscribe()
            State.TRANSCRIBING -> cancelTranscription()
        }
    }

    /** Accessibility button, shortcut and Quick Settings tile. */
    fun toggleFromShortcut(fromQuickSettings: Boolean = false) {
        handler.post {
            if (fromQuickSettings) {
                // DISMISS_NOTIFICATION_SHADE exists from Android 12; on 11,
                // Back closes the shade.
                performGlobalAction(
                    if (android.os.Build.VERSION.SDK_INT >= 31) GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE else GLOBAL_ACTION_BACK,
                )
            }
            // Give the shade time to close so focus is back in the app before
            // the target field is captured.
            handler.postDelayed({ onTap() }, if (fromQuickSettings) 350L else 0L)
        }
    }

    private fun startRecording() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showFeedback(getString(R.string.service_mic_off), 4000)
            return
        }
        val c =
            AudioCapture(
                maxBytes = MAX_PCM_BYTES,
                onLevel = { lvl -> handler.post { if (state == State.RECORDING) overlay?.setLevel(lvl) } },
                onLimit = {
                    handler.post {
                        if (state == State.RECORDING) {
                            stopAndTranscribe(
                                notice =
                                    getString(
                                        R.string.service_limit_reached,
                                        clock(MAX_PCM_BYTES.toLong() * 1000 / AudioCapture.BYTES_PER_SECOND),
                                    ),
                            )
                        }
                    }
                },
                onError = { reason ->
                    handler.post {
                        if (state == State.RECORDING) {
                            // Transcribe what was captured, and say it may be cut short.
                            stopAndTranscribe(notice = getString(R.string.service_maybe_incomplete, reason))
                        }
                    }
                },
            )
        when (val r = c.start()) {
            is AudioCapture.StartResult.Failed -> {
                showFeedback(r.reason, 3500)
                return
            }
            AudioCapture.StartResult.Started -> Unit
        }
        // Warm the on-device model while the user speaks (it may have been
        // released after idling).
        if (prefs().getBoolean("use_local", true)) thread(name = "verbatide-model") { LocalEngine.ensureLoaded(this) }
        capture = c
        // New dictation → new identity for its callbacks.
        attemptToken++
        recordingStartedAt = SystemClock.elapsedRealtime()
        state = State.RECORDING
        haptic(true)
        handler.post(recordingTicker)
        // A long-lived service may never restart, so the day boundary for the
        // usage probe gets noticed here (cheap; skipped while one runs).
        QuotaChecker.maybeCheckDaily(this)
    }

    private fun discardRecording() {
        if (state != State.RECORDING) return
        handler.removeCallbacks(recordingTicker)
        attemptToken++
        capture?.discard()
        capture = null
        state = State.IDLE
        haptic(false)
        showFeedback(getString(R.string.service_recording_discarded), 1500)
    }

    private fun cancelTranscription() {
        Log.i(TAG, "Cancel requested")
        // Invalidate every in-flight callback, then abort this service's own
        // transports (a benchmark or redo run holds its own).
        attemptToken++
        chainRun?.cancel()
        chainRun = null
        pendingTarget = null
        // A cancelled dictation gets no history entry, so its kept audio
        // would be an orphan nobody can see or delete.
        recording.discard()
        state = State.IDLE
        showFeedback(getString(R.string.service_cancelled), 1500)
    }

    /**
     * Something the user must hear about this dictation beyond the result
     * (it was cut at the length limit, the mic failed). Shown while working
     * and again with the result. Main thread only.
     */
    private var pendingNotice: String? = null

    private fun stopAndTranscribe(notice: String? = null) {
        handler.removeCallbacks(recordingTicker)
        val c = capture ?: return
        capture = null
        state = State.TRANSCRIBING
        haptic(true)
        pendingNotice = notice
        showFeedback(
            if (notice != null) getString(R.string.service_notice_transcribing, notice) else getString(R.string.service_transcribing),
            durationMs = 0,
            announce = true,
        )
        // The field the user dictated into, captured now: the result goes
        // there and nowhere else, even if they switch apps while waiting.
        pendingTarget = injector.captureTarget()
        val token = attemptToken
        // Any handle still held belongs to a dictation that was superseded
        // before it reached history; it must not leak into this one.
        recording.discard()
        thread(name = "verbatide-stop") {
            val pcm = c.stop()
            if (token != attemptToken) return@thread
            if (pcm.size < SAMPLE_RATE / 5) { // under 0.1 s
                finish(token, getString(R.string.service_nothing_recorded))
                return@thread
            }
            val useLocal = prefs().getBoolean("use_local", true)
            if (useLocal) transcribeLocal(pcm, token) else transcribeApi(pcm, token, fromLocalFallback = false)
        }
    }

    /** Returns to idle with a message, if [token] is still the live dictation. */
    private fun finish(
        token: Long,
        message: String?,
        durationMs: Long = 3500,
    ) {
        handler.post {
            if (token != attemptToken) return@post
            pendingTarget = null
            pendingNotice = null
            state = State.IDLE
            if (message != null) overlay?.showMessage(message, durationMs) else overlay?.hideMessage()
        }
    }

    /**
     * On-device transcription. Fails closed: when the model is missing or still
     * loading, audio is NOT sent to the cloud unless the user explicitly turned
     * on the cloud fallback, and then the result says so.
     */
    private fun transcribeLocal(
        pcm: ByteArray,
        token: Long,
    ) {
        // Waits for a load that is still running at service start.
        val local = LocalEngine.ensureLoaded(this)
        if (!local) {
            if (prefs().getBoolean(KEY_LOCAL_CLOUD_FALLBACK, false)) {
                LogStore.add(TAG, "On-device model not ready; cloud fallback is on")
                transcribeApi(pcm, token, fromLocalFallback = true)
            } else {
                LogStore.add(TAG, "On-device model not ready; nothing sent")
                finish(token, getString(R.string.service_local_missing), 6000)
            }
            return
        }
        // Keep audio for local dictations too, when the user opted in (and
        // only then pay for a WAV copy of the recording).
        if (recording.wanted()) recording.save(WavWriter.encode(pcm))
        if (token != attemptToken) {
            recording.discard()
            return
        }
        val localModel = LocalEngine.loadedModel.ifBlank { LocalTranscriber.resolveModel(this) }
        try {
            val t0 = SystemClock.elapsedRealtime()
            val text = LocalEngine.transcribe(pcm, SAMPLE_RATE) { token == attemptToken }
            if (token != attemptToken) {
                recording.discard()
                return
            }
            if (text == null) {
                recordLocalFailure(localModel, "on-device model unloaded")
                finish(token, getString(R.string.service_local_unloaded))
                return
            }
            val ms = SystemClock.elapsedRealtime() - t0
            Log.i(TAG, "Local transcription: ${ms}ms, ${pcm.size / AudioCapture.BYTES_PER_SECOND}s audio")
            if (token != attemptToken) return
            handleTranscription(
                rawText = text,
                provider = "on-device",
                model = localModel,
                sttMs = ms,
                token = token,
            )
        } catch (e: Exception) {
            Log.e(TAG, "Local transcription failed", e)
            LogStore.add(TAG, "On-device transcription failed: ${e.javaClass.simpleName}")
            recordLocalFailure(localModel, "on-device error: ${e.javaClass.simpleName}")
            finish(token, getString(R.string.service_local_failed, e.message ?: e.javaClass.simpleName))
        }
    }

    /** Like a failed cloud attempt: kept audio becomes a retryable history entry instead of an orphan. */
    private fun recordLocalFailure(
        model: String,
        failure: String,
    ) {
        if (recording.id == null) return
        recording.record(recording.entry("", "on-device", model, null, 0, 0).copy(failure = failure))
    }

    private val sttTransport by lazy { CloudSttTransport(this) }
    private val chatTransport by lazy { CloudChatTransport(this) }
    private val processor by lazy { TranscriptProcessor { DictionaryManager.applyReplacements(this, it) } }

    private fun transcribeApi(
        pcm: ByteArray,
        token: Long,
        fromLocalFallback: Boolean,
    ) {
        val wav = WavWriter.encode(pcm)
        val p = prefs()
        // Chain order, minus providers the usage check already knows are dry,
        // minus anything without a key or (Custom) without a URL.
        val usable = ProviderChain.usable(p, ProviderConfig.Purpose.STT) { SecurePrefs.getSttApiKey(this, it).isNotBlank() }
        if (usable.isEmpty()) {
            val chain = ProviderConfig.chain(p, ProviderConfig.Purpose.STT)
            finish(
                token,
                if (chain.size > 1) {
                    getString(R.string.service_no_key_multi)
                } else {
                    getString(R.string.service_no_key_single)
                },
                5000,
            )
            return
        }
        if (fromLocalFallback) showFeedback(getString(R.string.service_local_fallback, usable.first().displayName), 0)
        // Keep the audio once, before the first request, so a failed dictation
        // can be retried from history. Already on a worker thread here.
        recording.save(wav)
        val language = p.getString("stt_language", "auto")
        val vocabulary = DictionaryManager.outputTerms(this) // reads the dictionary file
        handler.post { startStt(wav, usable, language, vocabulary, token, fromLocalFallback) }
    }

    /** Main thread. The chain tries [usable] in order: the whole backup-provider rule lives in [ProviderChain]. */
    private fun startStt(
        wav: ByteArray,
        usable: List<Provider>,
        language: String?,
        vocabulary: List<String>,
        token: Long,
        fromLocalFallback: Boolean,
    ) {
        if (token != attemptToken) return
        val p = prefs()
        val budget = TranscriberClient.budgetMs(wav)
        chainRun =
            newChain(ProviderConfig.Purpose.STT, usable, token, "STT", logAccepted = true, budget + 5_000L) { ProviderConfig.sttModelFor(p, it) }
                .runStt(sttTransport, wav, language, vocabulary) { o ->
                    when (o) {
                        is ChainOutcome.Accepted -> {
                            val hint = TranscriptProcessor.languageHint(p.getString("stt_language", "auto") ?: "auto", o.language)
                            val note = if (fromLocalFallback) getString(R.string.service_local_fallback_note, o.provider.displayName) else null
                            thread(name = "verbatide-result") {
                                handleTranscription(o.text, hint, o.provider.name.lowercase(), ProviderConfig.sttModelFor(p, o.provider), o.index, o.ms, token, note)
                            }
                        }
                        is ChainOutcome.Failed -> sttFailed(o, ProviderConfig.sttModelFor(p, o.provider), budget, token)
                    }
                }
    }

    /** Main thread: the last provider failed. */
    private fun sttFailed(
        o: ChainOutcome.Failed,
        model: String,
        budgetMs: Long,
        token: Long,
    ) {
        val summary = SafeError.summary(o.error)
        // Failed dictations still get an entry when the audio was kept, so
        // the user can retry the recording from history.
        if (recording.id != null) {
            // entry() checks the file on disk: off the main thread.
            thread(name = "verbatide-history") {
                recording.record(recording.entry("", o.provider.name.lowercase(), model, null, o.index, o.ms).copy(failure = summary))
            }
        }
        val message =
            when {
                o.timedOut -> getString(R.string.service_timeout, o.provider.displayName, budgetMs / 1000)
                o.error == null -> getString(R.string.service_no_speech)
                else -> getString(R.string.service_transcription_failed, SecurePrefs.redact(o.error).take(120))
            }
        finish(token, message, if (o.timedOut) 4000 else 5000)
    }

    /**
     * A chain for this dictation: stale once [token] is gone, replies and timers
     * delivered on the main thread, switches logged and announced.
     */
    private fun newChain(
        purpose: ProviderConfig.Purpose,
        providers: List<Provider>,
        token: Long,
        label: String,
        logAccepted: Boolean,
        timeoutMs: Long = 0,
        detail: (Provider) -> String,
    ) = ProviderChain(
        purpose,
        providers,
        PrefsHealthStore(prefs()),
        isCurrent = { token == attemptToken },
        post = { handler.post(it) },
        timer = { ms, task ->
            val r = Runnable { task() }
            handler.postDelayed(r, ms)
            Cancellable { handler.removeCallbacks(r) }
        },
        attemptTimeoutMs = timeoutMs,
        listener =
            DictationListener(
                label,
                detail,
                logAccepted,
                log = { LogStore.add(TAG, it) },
                announce = { showFeedback(it, 0) },
                switchNotice = { step, error, from, to ->
                    val why =
                        when {
                            step.parkThisProvider -> getString(R.string.dictation_reason_unavailable)
                            error == null -> getString(R.string.dictation_reason_empty)
                            else -> getString(R.string.dictation_reason_failed)
                        }
                    getString(R.string.dictation_switch_notice, from, why, to)
                },
            ),
    )

    /** Runs on a worker thread. Dictionary, voice commands, then the cleanup decision. */
    private fun handleTranscription(
        rawText: String?,
        languageHint: String? = null,
        provider: String,
        model: String,
        fallbackDepth: Int = 0,
        sttMs: Long = 0,
        token: Long,
        note: String? = null,
    ) {
        val p = prefs()
        val commandsOn = p.getBoolean(VoiceCommands.KEY_ENABLED, VoiceCommands.DEF_ENABLED)
        val prepared =
            processor.prepare(rawText, commandsOn, p.getBoolean("use_post_processing", false)) {
                ProviderChain.usable(p, ProviderConfig.Purpose.CHAT) { SecurePrefs.getChatApiKey(this, it).isNotBlank() }
            }
        when (prepared) {
            TranscriptProcessor.Prepared.Silent -> {
                // Nothing was said: no entry, so no kept recording either.
                recording.discard()
                finish(token, getString(R.string.service_no_speech))
            }
            TranscriptProcessor.Prepared.DeleteLast -> {
                recording.discard()
                handler.post {
                    if (token != attemptToken) return@post
                    val ok = injector.deleteLast()
                    finish(
                        token,
                        if (ok) getString(R.string.service_deleted_last) else getString(R.string.service_nothing_to_delete),
                        2500,
                    )
                }
            }
            is TranscriptProcessor.Prepared.Break -> {
                // A bare "new paragraph" / "new line" is not dictation: insert
                // the break, no history entry, and no kept recording either.
                recording.discard()
                deliver(token, prepared.text, entry = null, message = null)
            }
            is TranscriptProcessor.Prepared.Dictation -> {
                val text = prepared.text
                val stt = recording.entry(text, provider, model, languageHint, fallbackDepth, sttMs)
                when (val plan = prepared.cleanup) {
                    TranscriptProcessor.CleanupPlan.Off -> deliver(token, text, stt, note)
                    is TranscriptProcessor.CleanupPlan.Skip -> deliver(token, text, stt.copy(failure = plan.failure), plan.message)
                    is TranscriptProcessor.CleanupPlan.Run -> {
                        val request =
                            CleanupRequest(
                                text = text,
                                prompt = CleanupLevel.promptFor(p),
                                reasoning = PostProcessor.Reasoning.fromKey(p.getString("reasoning_effort", "off")),
                                languageHint = stt.lang,
                                keepTerms = DictionaryManager.outputTerms(this),
                                toneInstruction = ToneManager.instructionFor(this, pendingTarget?.packageName),
                            )
                        handler.post {
                            if (token != attemptToken) return@post
                            showFeedback(getString(R.string.service_cleaning), 0)
                            startCleanup(request, plan.providers, stt, token)
                        }
                    }
                }
            }
        }
    }

    /** Main thread. Cleanup counterpart of [startStt]: same chain, same fallback rule. */
    private fun startCleanup(
        request: CleanupRequest,
        usable: List<Provider>,
        stt: HistoryEntry,
        token: Long,
    ) {
        val p = prefs()
        val level = CleanupLevel.current(p)
        val reasoning = request.reasoning
        val detail = { provider: Provider -> "${ProviderConfig.chatModelFor(p, provider)}, ${level.key}, ${reasoning.label}" }
        chainRun =
            newChain(ProviderConfig.Purpose.CHAT, usable, token, "Cleanup", logAccepted = false, detail = detail)
                .runCleanup(chatTransport, request) { o ->
                    when (o) {
                        is ChainOutcome.Accepted ->
                            // The guard is O(words²): never on the main thread.
                            thread(name = "verbatide-guard") {
                                if (token != attemptToken) return@thread
                                val guardOn = p.getBoolean(CleanupLevel.KEY_GUARD, CleanupLevel.DEF_GUARD)
                                val s = processor.accept(request.text, o.text, level, request.toneInstruction.isNotBlank(), guardOn)
                                val name = o.provider.displayName
                                val v = s.verdict
                                if (v is CleanupGuard.Verdict.Reject && !s.cleaned) {
                                    LogStore.add(TAG, "Cleanup $name rejected: changed ${v.percent}% of words (allowed ${(v.allowed * 100).toInt()}%)")
                                } else {
                                    LogStore.add(TAG, "Cleanup $name OK in ${o.ms}ms, ${o.text.length} chars, ${((v?.changeRatio ?: 0.0) * 100).toInt()}% changed")
                                }
                                val entry = s.toEntry(stt, o.provider.name.lowercase(), ProviderConfig.chatModelFor(p, o.provider), reasoning, o.ms)
                                deliver(token, s.text, entry, s.message)
                            }
                        is ChainOutcome.Failed -> {
                            val s = processor.failed(request.text, o.error)
                            deliver(token, s.text, stt.copy(failure = s.failure.orEmpty()), s.message)
                        }
                    }
                }
    }

    /**
     * Final step: insert [text] into the captured field, record [entry], tell
     * the user what happened, return to idle. [message] adds context (e.g. the
     * guard kept the raw words); the insertion outcome is always reported.
     */
    private fun deliver(
        token: Long,
        text: String,
        entry: HistoryEntry?,
        message: String?,
    ) {
        handler.post {
            if (token != attemptToken) return@post
            val keep = prefs().getBoolean(KEY_KEEP_CLIPBOARD, false)
            val outcome = injector.insert(pendingTarget, text, keep)
            entry?.let { recording.record(it.copy(ts = System.currentTimeMillis())) }
            val outcomeText =
                when (outcome) {
                    TextInjector.Outcome.INSERTED, TextInjector.Outcome.PASTED -> null
                    TextInjector.Outcome.COPIED -> getString(R.string.service_outcome_copied)
                    TextInjector.Outcome.NO_FIELD -> getString(R.string.service_outcome_no_field)
                    TextInjector.Outcome.REFUSED -> getString(R.string.service_outcome_refused)
                }
            val full = listOfNotNull(pendingNotice, message, outcomeText).joinToString("\n")
            pendingNotice = null
            finish(token, full.ifBlank { getString(R.string.service_inserted) }, if (full.isBlank()) 1200 else 5000)
        }
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun prefs(): SharedPreferences = AppPrefs.of(this)
}

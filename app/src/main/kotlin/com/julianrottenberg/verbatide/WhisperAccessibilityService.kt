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
import okhttp3.Call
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

        /** ISO-639-1 → display name, for the cleanup language guard. */
        private val LANG_NAMES =
            mapOf(
                "en" to "English",
                "de" to "German",
                "es" to "Spanish",
                "fr" to "French",
                "it" to "Italian",
                "pt" to "Portuguese",
                "nl" to "Dutch",
                "pl" to "Polish",
                "ru" to "Russian",
                "tr" to "Turkish",
                "ja" to "Japanese",
                "ko" to "Korean",
                "zh" to "Chinese",
            )

        fun langName(code: String): String = LANG_NAMES[code.lowercase()] ?: code

        /** True while an on-device model is loaded and ready. */
        val localModelReady: Boolean get() = instance?.localTranscriber != null
    }

    private enum class State { IDLE, RECORDING, TRANSCRIBING }

    @Volatile
    private var state = State.IDLE
        set(value) {
            field = value
            handler.post {
                overlay?.mode =
                    when (value) {
                        State.IDLE -> BubbleView.Mode.IDLE
                        State.RECORDING -> BubbleView.Mode.RECORDING
                        State.TRANSCRIBING -> BubbleView.Mode.WORKING
                    }
                updateBubbleVisibility()
            }
        }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var injector: TextInjector

    private var overlay: BubbleOverlay? = null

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

    // Audio kept for this dictation, if the user opted in. Cleared once an
    // entry records it. Written from a worker thread and read from callbacks.
    @Volatile private var pendingRecordingId: String? = null

    @Volatile private var pendingRecordingDurMs: Int = 0

    @Volatile private var sttCall: Call? = null

    /** This service's own fal.ai job; cancelling it never touches a benchmark's. */
    @Volatile private var falJob: FalTranscriber.FalJob? = null

    @Volatile private var cleanupCall: Call? = null

    /** The field captured when recording stopped; the only place text may go. */
    @Volatile private var pendingTarget: TextInjector.Target? = null

    // Local transcription engine (loaded lazily). Decoding and swapping hold
    // [localLock], so a model switch never frees native memory mid-decode.
    @Volatile private var localTranscriber: LocalTranscriber? = null
    private val localLock = Any()

    /** Serializes model loads so a dictation waits for a load already running. */
    private val initLock = Any()

    private val recordingTicker =
        object : Runnable {
            override fun run() {
                if (state != State.RECORDING) return
                val ms = capture?.capturedMs ?: 0L
                val left = MAX_PCM_BYTES.toLong() * 1000 / AudioCapture.BYTES_PER_SECOND - ms
                val text =
                    if (left <= WARN_BEFORE_LIMIT_MS) {
                        "${clock(ms)} · ${left / 1000} s left"
                    } else {
                        "${clock(ms)} · tap to send, hold to discard"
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
        updateBubbleVisibility()
        // The accessibility button / shortcut toggles dictation without the
        // bubble: an entry point for TalkBack, Switch Access and one-handed use.
        runCatching { accessibilityButtonController.registerAccessibilityButtonCallback(buttonCallback) }
        thread(name = "verbatide-model") { initLocalModel() }
        // The overlay service, not the settings screen, is what runs day to
        // day, so the daily usage probe hangs off it.
        QuotaChecker.maybeCheckDaily(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            -> {
                updateBubbleVisibility()
                // The hierarchy is often not populated yet when
                // WINDOW_STATE_CHANGED fires: re-check shortly after so the
                // bubble appears once the input node exists.
                if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    handler.postDelayed(visibilityCheck, 300)
                    handler.postDelayed(visibilityCheck, 1000)
                }
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> scheduleVisibilityCheck(150)
        }
    }

    private val visibilityCheck = Runnable { updateBubbleVisibility() }

    private fun scheduleVisibilityCheck(delayMs: Long) {
        handler.removeCallbacks(visibilityCheck)
        handler.postDelayed(visibilityCheck, delayMs)
    }

    /**
     * The bubble shows only while a non-password text field has focus, or
     * while recording/transcribing (when it must stay reachable wherever focus
     * moved). Otherwise it is hidden so it never floats over unrelated apps.
     */
    private fun updateBubbleVisibility() {
        val o = overlay ?: return
        o.visible = state != State.IDLE || hasFocusedTextField()
    }

    private fun hasFocusedTextField(): Boolean {
        val roots =
            buildList {
                runCatching { rootInActiveWindow }.getOrNull()?.let { add(it) }
                runCatching { windows.filter { it.isActive || it.isFocused }.mapNotNull { it.root } }
                    .getOrNull()
                    ?.let { addAll(it) }
            }
        for (root in roots) {
            try {
                root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { if (TextInjector.isTextInput(it)) return true }
                if (TextInjector.findFocusedInput(root) != null) return true
            } catch (_: Exception) {
                // A window that vanished mid-walk; try the next.
            }
        }
        return false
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
        pendingRecordingId = null
        pendingRecordingDurMs = 0
        pendingTarget = null
        sttCall?.cancel()
        falJob?.cancel()
        falJob = null
        cleanupCall?.cancel()
        runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(buttonCallback) }
        overlay?.detach()
        overlay = null
        synchronized(localLock) {
            localTranscriber?.release()
            localTranscriber = null
        }
        super.onDestroy()
    }

    private fun initLocalModel() = synchronized(initLock) { loadLocalModel() }

    private fun loadLocalModel() {
        val modelName = prefs().getString("model_name", "") ?: ""
        val created =
            if (modelName.isBlank()) {
                LocalTranscriber.availableModels(this).firstOrNull()?.let {
                    Log.i(TAG, "Auto-detected model: $it")
                    LocalTranscriber.create(this, it)
                }
            } else {
                LocalTranscriber.create(this, modelName)
            }
        synchronized(localLock) {
            val old = localTranscriber
            localTranscriber = created
            old?.release()
        }
        Log.i(TAG, if (created != null) "Local transcription ready" else "No local model loaded")
    }

    /** Reload the local model (called from settings when the model changes). */
    fun reloadModel() {
        thread(name = "verbatide-model") { initLocalModel() }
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
            if (fromQuickSettings) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            // Give the shade time to close so focus is back in the app before
            // the target field is captured.
            handler.postDelayed({ onTap() }, if (fromQuickSettings) 350L else 0L)
        }
    }

    private fun startRecording() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showFeedback("Microphone access is off. Open Verbatide to allow it.", 4000)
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
                                notice = "Reached the ${clock(MAX_PCM_BYTES.toLong() * 1000 / AudioCapture.BYTES_PER_SECOND)} limit",
                            )
                        }
                    }
                },
                onError = { reason ->
                    handler.post {
                        if (state == State.RECORDING) {
                            // Transcribe what was captured, and say it may be cut short.
                            stopAndTranscribe(notice = "$reason; the recording may be incomplete")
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
        showFeedback("Recording discarded", 1500)
    }

    private fun cancelTranscription() {
        Log.i(TAG, "Cancel requested")
        // Invalidate every in-flight callback, then abort this service's own
        // transports (a benchmark or redo run holds its own).
        attemptToken++
        sttCall?.cancel()
        sttCall = null
        falJob?.cancel()
        falJob = null
        cleanupCall?.cancel()
        cleanupCall = null
        pendingTarget = null
        state = State.IDLE
        showFeedback("Cancelled", 1500)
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
        showFeedback(if (notice != null) "$notice. Transcribing…" else "Transcribing…", durationMs = 0, announce = true)
        // The field the user dictated into, captured now: the result goes
        // there and nowhere else, even if they switch apps while waiting.
        pendingTarget = injector.captureTarget()
        val token = attemptToken
        // A dictation that never reaches the cloud must not inherit the
        // previous dictation's audio handle.
        pendingRecordingId = null
        pendingRecordingDurMs = 0
        thread(name = "verbatide-stop") {
            val pcm = c.stop()
            if (token != attemptToken) return@thread
            if (pcm.size < SAMPLE_RATE / 5) { // under 0.1 s
                finish(token, "Nothing was recorded")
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
        // Wait for a load that is still running at service start.
        val local =
            localTranscriber ?: synchronized(initLock) {
                // Blocks while the startup load runs; loads only if that
                // produced nothing but a model is on disk now.
                localTranscriber ?: if (LocalTranscriber.availableModels(this).isNotEmpty()) {
                    loadLocalModel()
                    localTranscriber
                } else {
                    null
                }
            }
        if (local == null) {
            if (prefs().getBoolean(KEY_LOCAL_CLOUD_FALLBACK, false)) {
                LogStore.add(TAG, "On-device model not ready; cloud fallback is on")
                transcribeApi(pcm, token, fromLocalFallback = true)
            } else {
                LogStore.add(TAG, "On-device model not ready; nothing sent")
                finish(token, "On-device model isn't ready. Download one in Verbatide › Transcription. Nothing was sent.", 6000)
            }
            return
        }
        // Keep audio for local dictations too, when the user opted in.
        saveAudio(WavWriter.encode(pcm))
        try {
            val samples = FloatArray(pcm.size / 2)
            for (i in samples.indices) {
                val lo = pcm[i * 2].toInt() and 0xFF
                val hi = pcm[i * 2 + 1].toInt()
                samples[i] = ((hi shl 8) or lo).toShort().toFloat() / 32768f
            }
            val t0 = SystemClock.elapsedRealtime()
            val text =
                synchronized(localLock) {
                    // Resolve the recognizer only now, under the lock that
                    // release() also takes: the instance captured earlier may
                    // have been freed by a model switch or by onDestroy while
                    // we waited, and decoding with it would touch freed native
                    // memory.
                    if (token != attemptToken) return
                    val current = localTranscriber
                    if (current == null) {
                        finish(token, "The on-device model was unloaded. Try again.")
                        return
                    }
                    current.transcribe(samples, SAMPLE_RATE)
                }
            val ms = SystemClock.elapsedRealtime() - t0
            Log.i(TAG, "Local transcription: ${ms}ms, ${samples.size / SAMPLE_RATE}s audio")
            if (token != attemptToken) return
            handleTranscriptionResult(
                rawText = text,
                provider = "on-device",
                model = prefs().getString("model_name", "") ?: "",
                sttMs = ms,
                token = token,
            )
        } catch (e: Exception) {
            Log.e(TAG, "Local transcription failed", e)
            LogStore.add(TAG, "On-device transcription failed: ${e.javaClass.simpleName}")
            finish(token, "On-device transcription failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun transcribeApi(
        pcm: ByteArray,
        token: Long,
        fromLocalFallback: Boolean,
    ) {
        val wav = WavWriter.encode(pcm)
        val p = prefs()
        val sttLanguage = p.getString("stt_language", "auto")
        // Chain order, minus providers the usage check already knows are dry,
        // minus anything without a key or (Custom) without a URL.
        val usable =
            ProviderHealth
                .sttChain(p)
                .filter { SecurePrefs.getSttApiKey(this, it).isNotBlank() }
                .filter { ProviderConfig.isReady(p, ProviderConfig.Purpose.STT, it) }
        if (usable.isEmpty()) {
            val chain = ProviderConfig.chain(p, ProviderConfig.Purpose.STT)
            finish(
                token,
                if (chain.size > 1) {
                    "No transcription provider has a key. Add one in Verbatide › Transcription."
                } else {
                    "Add an API key in Verbatide › Transcription."
                },
                5000,
            )
            return
        }
        if (fromLocalFallback) showFeedback("On-device not ready. Using ${usable.first().displayName}…", 0)
        // Keep the audio once, before the first request, so a failed dictation
        // can be retried from history. Already on a worker thread here.
        saveAudio(wav)
        handler.post { attemptStt(wav, usable, 0, sttLanguage, token, fromLocalFallback) }
    }

    /**
     * Writes this dictation's WAV when the user opted into keeping audio.
     * Runs on a worker thread; the id is only published once the write worked.
     */
    private fun saveAudio(wav: ByteArray) {
        val p = prefs()
        if (!RecordingStore.enabled(p) || !HistoryManager.enabled(p)) return
        val id = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID().toString().take(8)}"
        if (RecordingStore.save(this, id, wav) == null) return
        pendingRecordingId = id
        pendingRecordingDurMs = (wav.size - 44).coerceAtLeast(0) / 32
    }

    /**
     * Tries [usable] in order, moving to the next provider when this one is out
     * of quota or its key is rejected — the whole backup-provider rule.
     */
    private fun attemptStt(
        wav: ByteArray,
        usable: List<Provider>,
        index: Int,
        sttLanguage: String?,
        token: Long,
        fromLocalFallback: Boolean,
    ) {
        if (token != attemptToken) return
        val provider =
            usable.getOrNull(index) ?: run {
                finish(token, "No transcription provider available")
                return
            }
        val apiKey = SecurePrefs.getSttApiKey(this, provider)
        val startedAt = SystemClock.elapsedRealtime()
        val model = ProviderConfig.sttModelFor(prefs(), provider)
        LogStore.add(TAG, "STT ${provider.displayName} attempt ${index + 1}/${usable.size} ($model)")
        // A timeout instance per attempt; the budget scales with audio length.
        val budget = TranscriberClient.budgetMs(wav)
        val timeout =
            Runnable {
                if (token != attemptToken || state != State.TRANSCRIBING) return@Runnable
                Log.w(TAG, "Transcription timed out")
                LogStore.add(TAG, "STT ${provider.displayName} timed out after ${budget / 1000}s")
                cancelTranscription()
                showFeedback("${provider.displayName} didn't answer in ${budget / 1000} s. Try again.", 4000)
            }
        handler.postDelayed(timeout, budget + 5_000L)
        val onResult: (String?, String?, String?) -> Unit = { text, language, error ->
            handler.post cb@{
                val ms = SystemClock.elapsedRealtime() - startedAt
                handler.removeCallbacks(timeout)
                if (token != attemptToken) return@cb
                when (val step = FallbackPolicy.afterAttempt(text, error, index, usable.size)) {
                    FallbackPolicy.Step.Accept -> {
                        ProviderHealth.clear(prefs(), provider, ProviderConfig.Purpose.STT)
                        ProviderHealth.markOk(prefs(), provider, ProviderConfig.Purpose.STT)
                        LogStore.add(
                            TAG,
                            "STT ${provider.displayName} OK in ${ms}ms, ${text.orEmpty().length} chars${language?.let { ", lang=$it" } ?: ""}",
                        )
                        // Prefer the pinned language; else the detected one, so
                        // cleanup knows what NOT to translate.
                        val pinned = prefs().getString("stt_language", "auto") ?: "auto"
                        val hint = if (pinned != "auto") langName(pinned) else language
                        thread(name = "verbatide-result") {
                            handleTranscriptionResult(
                                rawText = text,
                                languageHint = hint,
                                provider = provider.name.lowercase(),
                                model = model,
                                fallbackDepth = index,
                                sttMs = ms,
                                token = token,
                                note = if (fromLocalFallback) "On-device not ready: used ${provider.displayName}" else null,
                            )
                        }
                    }
                    is FallbackPolicy.Step.TryNext -> {
                        moveOn(provider, ProviderConfig.Purpose.STT, usable[index + 1], step, error, ms)
                        attemptStt(wav, usable, index + 1, sttLanguage, token, fromLocalFallback)
                    }
                    is FallbackPolicy.Step.Fail -> {
                        if (step.parkThisProvider) ProviderHealth.block(prefs(), provider, ProviderConfig.Purpose.STT, error ?: "unusable")
                        LogStore.add(TAG, "STT ${provider.displayName} failed in ${ms}ms: ${SecurePrefs.redact(error ?: "empty transcript")}")
                        // Failed dictations still get an entry when the audio was
                        // kept, so the user can retry the recording from history.
                        if (pendingRecordingId != null) {
                            record(
                                entry("", provider.name.lowercase(), model, null, index, ms)
                                    .copy(failure = SecurePrefs.redact(error ?: "empty transcript").take(200)),
                            )
                        }
                        finish(token, if (error == null) "No speech detected" else "Transcription failed: ${SecurePrefs.redact(error).take(120)}", 5000)
                    }
                }
            }
        }

        when (provider) {
            Provider.FAL -> {
                falJob = FalTranscriber.transcribe(wav, apiKey, sttLanguage) { r -> onResult(r.text, r.language, r.error) }
            }
            else -> {
                sttCall =
                    TranscriberClient.transcribe(
                        wavData = wav,
                        apiKey = apiKey,
                        sttUrl = ProviderConfig.sttUrlFor(prefs(), provider),
                        sttModel = model,
                        language = sttLanguage,
                        vocabulary = DictionaryManager.outputTerms(this),
                    ) { result -> onResult(result.text, result.language, result.error) }
            }
        }
    }

    /** Parks [provider] if the policy says so, logs and announces the hand-over to [next]. */
    private fun moveOn(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        next: Provider,
        step: FallbackPolicy.Step.TryNext,
        error: String?,
        ms: Long,
    ) {
        if (step.parkThisProvider) ProviderHealth.block(prefs(), provider, purpose, error ?: step.reason)
        LogStore.add(
            TAG,
            "Switch: ${provider.displayName} → ${next.displayName} (${step.reason}) after ${ms}ms: ${SecurePrefs.redact(error ?: "empty result")}",
        )
        val why = if (step.parkThisProvider) "unavailable" else "returned nothing"
        showFeedback("${provider.displayName} $why. Trying ${next.displayName}…", 0)
    }

    /** Runs on a worker thread. Applies dictionary, voice commands, then cleanup. */
    private fun handleTranscriptionResult(
        rawText: String?,
        languageHint: String? = null,
        provider: String,
        model: String,
        fallbackDepth: Int = 0,
        sttMs: Long = 0,
        token: Long,
        note: String? = null,
    ) {
        if (rawText.isNullOrBlank()) {
            finish(token, "No speech detected")
            return
        }
        // Dictionary replacements run on every transcript (cloud or local), so
        // they hold even when the provider ignored the vocabulary hint.
        val dictText = DictionaryManager.applyReplacements(this, rawText)

        // Voice commands are handled here, not in the prompt, so they behave
        // the same whatever cleanup level is chosen.
        val commandsOn = prefs().getBoolean(VoiceCommands.KEY_ENABLED, VoiceCommands.DEF_ENABLED)
        when (val cmd = if (commandsOn) VoiceCommands.parse(dictText) else null) {
            VoiceCommands.Command.DeleteLast -> {
                handler.post {
                    if (token != attemptToken) return@post
                    val ok = injector.deleteLast()
                    finish(token, if (ok) "Deleted the last dictation" else "Nothing to delete here", 2500)
                }
                return
            }
            is VoiceCommands.Command.Break -> {
                // A bare "new paragraph" / "new line" is not dictation: insert
                // the break, no history entry.
                deliver(token, cmd.text, entry = null, message = null)
                return
            }
            null -> Unit
        }

        val text = VoiceCommands.inlineIfEnabled(commandsOn, dictText)
        val stt = entry(text, provider, model, languageHint, fallbackDepth, sttMs)
        val p = prefs()

        if (!p.getBoolean("use_post_processing", false)) {
            deliver(token, text, stt, note)
            return
        }
        if (text.length > PostProcessor.MAX_INPUT_CHARS) {
            deliver(token, text, stt.copy(failure = "too long to clean up"), "Too long to clean up. Inserted as spoken.")
            return
        }
        val usable =
            ProviderHealth
                .chatChain(p)
                .filter { SecurePrefs.getChatApiKey(this, it).isNotBlank() }
                .filter { ProviderConfig.isReady(p, ProviderConfig.Purpose.CHAT, it) }
        if (usable.isEmpty()) {
            deliver(token, text, stt.copy(failure = "cleanup key missing"), "Cleanup has no API key. Inserted as spoken.")
            return
        }
        handler.post {
            if (token != attemptToken) return@post
            showFeedback("Cleaning up…", 0)
            attemptCleanup(text, CleanupLevel.promptFor(p), usable, 0, stt, token)
        }
    }

    /** Cleanup counterpart of [attemptStt]: same order, same fallback rule. */
    private fun attemptCleanup(
        text: String,
        prompt: String,
        usable: List<Provider>,
        index: Int,
        stt: HistoryEntry,
        token: Long,
    ) {
        if (token != attemptToken) return
        val provider =
            usable.getOrNull(index) ?: run {
                deliver(token, text, stt.copy(failure = "cleanup failed on every provider"), "Cleanup failed. Inserted as spoken.")
                return
            }
        val startedAt = SystemClock.elapsedRealtime()
        val p = prefs()
        val model = ProviderConfig.chatModelFor(p, provider)
        val reasoning = PostProcessor.Reasoning.fromKey(p.getString("reasoning_effort", "off"))
        val level = CleanupLevel.current(p)
        val tone = ToneManager.instructionFor(this, pendingTarget?.packageName)
        LogStore.add(TAG, "Cleanup ${provider.displayName} attempt ${index + 1}/${usable.size} ($model, ${level.key}, ${reasoning.label})")

        cleanupCall =
            PostProcessor.process(
                text = text,
                prompt = prompt,
                apiKey = SecurePrefs.getChatApiKey(this, provider),
                chatUrl = ProviderConfig.chatUrlFor(p, provider),
                chatModel = model,
                reasoning = reasoning,
                languageHint = stt.lang,
                keepTerms = DictionaryManager.outputTerms(this),
                toneInstruction = tone,
            ) { result ->
                handler.post cb@{
                    if (token != attemptToken) return@cb
                    val cleaned = result.text
                    val ms = SystemClock.elapsedRealtime() - startedAt
                    when (val step = FallbackPolicy.afterAttempt(cleaned, result.error, index, usable.size)) {
                        FallbackPolicy.Step.Accept -> {
                            val out = cleaned.orEmpty()
                            ProviderHealth.clear(prefs(), provider, ProviderConfig.Purpose.CHAT)
                            ProviderHealth.markOk(prefs(), provider, ProviderConfig.Purpose.CHAT)
                            val cleanedEntry =
                                stt.copy(
                                    text = out,
                                    // Keep the pre-cleanup text so history can show
                                    // the difference and re-run cleanup without STT.
                                    rawText = stt.text,
                                    cleaned = true,
                                    cleanupProvider = provider.name.lowercase(),
                                    cleanupModel = model,
                                    reasoning =
                                        if (reasoning == PostProcessor.Reasoning.DEFAULT || reasoning == PostProcessor.Reasoning.AUTO) "" else reasoning.key,
                                    cleanupMs = ms,
                                )
                            val guardOn = prefs().getBoolean(CleanupLevel.KEY_GUARD, CleanupLevel.DEF_GUARD)
                            val verdict = CleanupGuard.check(text, out, level, hasTone = tone.isNotBlank())
                            if (guardOn && verdict is CleanupGuard.Verdict.Reject) {
                                LogStore.add(TAG, "Cleanup ${provider.displayName} rejected: changed ${verdict.percent}% of words (allowed ${(verdict.allowed * 100).toInt()}%)")
                                deliver(
                                    token,
                                    text,
                                    cleanedEntry.copy(
                                        text = text,
                                        cleaned = false,
                                        failure = "cleanup changed ${verdict.percent}% of words; kept your words",
                                    ),
                                    "Kept your words: cleanup changed too much",
                                )
                            } else {
                                LogStore.add(TAG, "Cleanup ${provider.displayName} OK in ${ms}ms, ${out.length} chars, ${(verdict.changeRatio * 100).toInt()}% changed")
                                deliver(token, out, cleanedEntry, null)
                            }
                        }
                        is FallbackPolicy.Step.TryNext -> {
                            moveOn(provider, ProviderConfig.Purpose.CHAT, usable[index + 1], step, result.error, ms)
                            attemptCleanup(text, prompt, usable, index + 1, stt, token)
                        }
                        is FallbackPolicy.Step.Fail -> {
                            if (step.parkThisProvider) {
                                ProviderHealth.block(prefs(), provider, ProviderConfig.Purpose.CHAT, result.error ?: "unusable")
                            }
                            val reason = SecurePrefs.redact(result.error).take(90).ifBlank { null }
                            LogStore.add(TAG, "Cleanup ${provider.displayName} failed: ${SecurePrefs.redact(result.error)}")
                            deliver(
                                token,
                                text,
                                stt.copy(failure = SecurePrefs.redact(result.error ?: "cleanup failed").take(200)),
                                if (reason != null) "Cleanup failed ($reason). Inserted as spoken." else "Cleanup failed. Inserted as spoken.",
                            )
                        }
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
            entry?.let { record(it.copy(ts = System.currentTimeMillis())) }
            val outcomeText =
                when (outcome) {
                    TextInjector.Outcome.INSERTED, TextInjector.Outcome.PASTED -> null
                    TextInjector.Outcome.COPIED -> "You left the field, so it's on the clipboard. Paste it where you want it."
                    TextInjector.Outcome.NO_FIELD -> "No text field was selected. It's on the clipboard."
                }
            val full = listOfNotNull(pendingNotice, message, outcomeText).joinToString("\n")
            pendingNotice = null
            finish(token, full.ifBlank { "Inserted" }, if (full.isBlank()) 1200 else 5000)
        }
    }

    /** A history record for one dictation; the timestamp is set on delivery. */
    private fun entry(
        text: String,
        provider: String,
        model: String,
        languageHint: String?,
        fallbackDepth: Int,
        sttMs: Long,
    ): HistoryEntry {
        val id = pendingRecordingId?.takeIf { RecordingStore.fileFor(this, it).isFile }
        return HistoryEntry(
            ts = System.currentTimeMillis(),
            text = text,
            provider = provider,
            lang = languageHint,
            model = model,
            fallbackDepth = fallbackDepth,
            sttMs = sttMs,
            recording = id ?: "",
            durMs = if (id != null) pendingRecordingDurMs else 0,
        )
    }

    private fun record(e: HistoryEntry) {
        // Hand the file reference over before the write: the entry owns it even
        // if the append happens on another thread.
        val id = pendingRecordingId
        if (id != null) {
            RecordingStore.registerInFlight(id)
            pendingRecordingId = null
            pendingRecordingDurMs = 0
        }
        // A full read + rewrite of the history file; never on the main thread
        // inside someone else's app.
        thread(name = "verbatide-history") {
            HistoryManager.append(this, e)
            if (id != null) RecordingStore.releaseInFlight(id)
        }
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun prefs(): SharedPreferences = getSharedPreferences("phonewhisper", MODE_PRIVATE)
}

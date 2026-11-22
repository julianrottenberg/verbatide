package com.julianrottenberg.verbatide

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

/**
 * Dictation service: the floating bubble, recording, transcription, cleanup
 * and insertion into the focused field of whatever app is in front.
 *
 * Collaborators: [BubbleView] draws the button, [AudioCapture] records,
 * [TextInjector] captures the target field at stop and inserts into it,
 * [DictationPipeline] does everything after the recorder stops. This class
 * is the state machine around them.
 */
class WhisperAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: WhisperAccessibilityService? = null
            private set
        private const val TAG = "Verbatide"

        /** How long the "Tap again to cancel" prompt waits for the second tap. */
        private const val CANCEL_CONFIRM_MS = 2500L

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
            if (field != value) {
                stateChanges++
                tapPolicy.disarm()
            }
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
    private val injector by lazy { TextInjector(this) }

    private var overlay: BubbleOverlay? = null
    private var focusTracker: FocusTracker? = null

    /** Deletes a failed dictation's audio, kept for a retry, when its day is up. */
    private val retryAudio by lazy {
        RetryAudioSchedule(
            HandlerDictationThreads(handler),
            due = { HistoryManager.retryAudioDue(this) },
            now = System::currentTimeMillis,
            expire = { HistoryManager.expireRetryAudio(this) },
        )
    }

    // A field: SharedPreferences holds its listeners weakly.
    private val retryDueListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == HistoryManager.KEY_RETRY_AUDIO_DUE) retryAudio.update()
        }

    @Volatile private var capture: AudioCapture? = null
    private var recordingStartedAt = 0L

    /** Everything after the recorder stops: transcription, cleanup, insertion, history. */
    private val pipeline by lazy {
        DictationPipeline(
            prefs = prefs(),
            processor = TranscriptProcessor(uiStrings()) { DictionaryManager.applyReplacements(this, it) },
            local = EngineLocalStt(this),
            sttTransport = CloudSttTransport(this),
            chatTransport = CloudChatTransport(this),
            health = PrefsHealthStore(prefs()),
            field = injector,
            recording = PendingRecording(this),
            lookups = ContextDictationLookups(this),
            ui =
                object : DictationUi {
                    override fun progress(text: String) = showFeedback(text, 0)

                    override fun finished(
                        message: String?,
                        durationMs: Long,
                    ) {
                        state = State.IDLE
                        if (message != null) overlay?.showMessage(message, durationMs) else overlay?.hideMessage()
                    }
                },
            // getString(id, *emptyArray()) still runs String.format, which
            // would choke on a literal % in a string that takes no arguments.
            strings = uiStrings(),
            threads = HandlerDictationThreads(handler),
            clock = SystemDictationClock,
            log = LogStoreDictationLog(TAG),
        )
    }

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

    override fun onServiceConnected() {
        instance = this
        PostProcessor.migrateLegacyDefaultPrompt(this)
        LogStore.attach(this)
        // History retention also applies when nothing is dictated for weeks.
        Workers.run("verbatide-history") { HistoryManager.tidy(this) }
        prefs().registerOnSharedPreferenceChangeListener(retryDueListener)
        retryAudio.update()
        // The opt-in daily backup (a prefs read when it is off or not due).
        CloudBackup.maybeAutoBackup(this)
        overlay =
            BubbleOverlay(
                service = this,
                prefs = prefs(),
                onTap = ::onTap,
                onDiscard = ::discardRecording,
                canDiscard = { state == State.RECORDING },
            ).takeIf { it.attach() }
        if (overlay == null) LogStore.add("service", "The bubble window was refused; the accessibility connection went away while connecting")
        focusTracker = FocusTracker(this) { focused -> updateBubbleVisibility(focused) }.also { it.schedule() }
        // Recordings no history entry refers to (from an older version, or a
        // crash between saving the audio and writing the entry) are removed.
        Workers.run("verbatide-history") { RecordingStore.sweepOrphans(this) }
        // The on-device model is not loaded here: that would keep about 150 MB
        // resident after every boot whether or not anyone dictates. Recording
        // start loads it while the user speaks (see startRecording).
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

            // Content changes stream in while anything scrolls or animates:
            // re-check focus, but never walk the tree for them.
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> tracker.schedule(150, walk = false)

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
        LogStore.flush()
        instance = null
        // A destroyed service must not keep the mic open or insert a late
        // response into another app.
        pipeline.cancel()
        prefs().unregisterOnSharedPreferenceChangeListener(retryDueListener)
        retryAudio.stop()
        handler.removeCallbacksAndMessages(null)
        capture?.discard()
        capture = null
        focusTracker?.quit()
        focusTracker = null
        overlay?.detach()
        overlay = null
        // Off the main thread: release() waits for a running decode, and
        // blocking onDestroy on it could freeze the UI (ANR).
        Workers.run("verbatide-model") { LocalEngine.release() }
        super.onDestroy()
    }

    /** Reload the local model (called from settings when the model changes). */
    fun reloadModel() {
        Workers.run("verbatide-model") { LocalEngine.reload(this) }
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

    private val tapPolicy = TapPolicy(CANCEL_CONFIRM_MS)

    // Counts state changes; a cancel arm belongs to the state it was set in.
    private var stateChanges = 0

    private fun onTap() {
        // The bubble floats over other apps, so a stray tap is easy; while
        // transcribing it only asks, and a second tap cancels (TapPolicy).
        when (tapPolicy.onTap(state, stateChanges, SystemClock.elapsedRealtime())) {
            TapPolicy.Action.START -> startRecording()
            TapPolicy.Action.STOP -> stopAndTranscribe()
            TapPolicy.Action.ASK_TO_CANCEL ->
                showFeedback(getString(R.string.service_tap_again_to_cancel), CANCEL_CONFIRM_MS, announce = true)
            TapPolicy.Action.CANCEL -> cancelTranscription()
        }
    }

    /**
     * The Quick Settings tile: the way to dictate without the bubble, for
     * TalkBack, Switch Access and one-handed use.
     */
    fun toggleFromTile() {
        handler.post {
            // DISMISS_NOTIFICATION_SHADE exists from Android 12; on 11, Back
            // closes the shade.
            performGlobalAction(
                if (android.os.Build.VERSION.SDK_INT >= 31) GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE else GLOBAL_ACTION_BACK,
            )
            // Give the shade time to close so focus is back in the app before
            // the target field is captured.
            handler.postDelayed({ onTap() }, 350L)
        }
    }

    private fun startRecording() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showFeedback(getString(R.string.service_mic_off), 4000)
            return
        }
        // The accessibility button and shortcut work on the lock screen, where
        // a dictation could type into whatever the lock screen shows. The
        // Quick Settings tile asks to unlock first; these refuse.
        if ((getSystemService(KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isKeyguardLocked == true) {
            showFeedback(getString(R.string.service_locked), 3500)
            return
        }
        if (BenchmarkRunner.localRunning) {
            showFeedback(getString(R.string.service_benchmark_running), 3500)
            return
        }
        // From the tile or shortcut a password field can have focus (the
        // bubble never shows there). Refuse before the microphone opens.
        if (injector.passwordFocused()) {
            showFeedback(getString(R.string.service_password_field_start), 4000)
            return
        }
        // Nothing could transcribe it (no model, no key): say so now rather
        // than after the user has spoken.
        SetupStatus.blocker(this)?.let { blocker ->
            val message =
                when (blocker) {
                    SetupStatus.Companion.Blocker.NO_MODEL -> R.string.service_local_missing_start
                    SetupStatus.Companion.Blocker.NO_KEY_MULTI -> R.string.service_no_key_multi
                    SetupStatus.Companion.Blocker.NO_KEY_SINGLE -> R.string.service_no_key_single
                }
            showFeedback(getString(message), 5000)
            return
        }
        val c =
            AudioCapture(
                strings = uiStrings(),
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
        if (prefs().getBoolean(AppPrefs.KEY_USE_LOCAL, true)) Workers.run("verbatide-model") { LocalEngine.ensureLoaded(this) }
        capture = c
        // New dictation → new identity for its callbacks.
        pipeline.invalidate()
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
        pipeline.invalidate()
        capture?.discard()
        capture = null
        state = State.IDLE
        haptic(false)
        showFeedback(getString(R.string.service_recording_discarded), 1500)
    }

    private fun cancelTranscription() {
        Log.i(TAG, "Cancel requested")
        pipeline.cancel()
        state = State.IDLE
        showFeedback(getString(R.string.service_cancelled), 1500)
    }

    private fun stopAndTranscribe(notice: String? = null) {
        handler.removeCallbacks(recordingTicker)
        val c = capture ?: return
        capture = null
        state = State.TRANSCRIBING
        haptic(true)
        showFeedback(
            if (notice != null) getString(R.string.service_notice_transcribing, notice) else getString(R.string.service_transcribing),
            durationMs = 0,
            announce = true,
        )
        // The field the user dictated into, captured right away (on the
        // pipeline's worker, it is IPC): the result goes there and nowhere
        // else, even if they switch apps while waiting.
        pipeline.start(injector::captureTarget, notice) { c.stop() }
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun prefs(): SharedPreferences = AppPrefs.of(this)
}

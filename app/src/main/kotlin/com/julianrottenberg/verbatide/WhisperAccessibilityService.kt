package com.julianrottenberg.verbatide

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import okhttp3.Call
import kotlin.concurrent.thread
import kotlin.math.abs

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
        private const val MARGIN_DP = 8
        private const val FEEDBACK_GAP_DP = 4

        // Settings keys owned by the service.
        const val KEY_LOCAL_CLOUD_FALLBACK = "local_cloud_fallback"
        const val KEY_KEEP_CLIPBOARD = "keep_clipboard_copy"
        const val KEY_HAPTICS = "bubble_haptics"
        private const val KEY_BUBBLE_SIDE = "bubble_side_end"
        private const val KEY_BUBBLE_Y = "bubble_y_permille"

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
                bubble?.mode =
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

    private var bubble: BubbleView? = null
    private var feedbackView: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var feedbackParams: WindowManager.LayoutParams? = null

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

    private val dp get() = resources.displayMetrics.density
    private val screenW get() = resources.displayMetrics.widthPixels
    private val screenH get() = resources.displayMetrics.heightPixels

    private val hideFeedback =
        Runnable {
            feedbackView
                ?.animate()
                ?.alpha(0f)
                ?.setDuration(180)
                ?.withEndAction { feedbackView?.visibility = View.GONE }
                ?.start()
        }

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
        showOverlay()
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
        val view = bubble ?: return
        val visible = state != State.IDLE || hasFocusedTextField()
        val newVis = if (visible) View.VISIBLE else View.GONE
        if (view.visibility != newVis) {
            view.visibility = newVis
            if (!visible) feedbackView?.visibility = View.GONE
        }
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
        handler.post { placeBubbleFromPrefs() }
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
        removeOverlay()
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

    // --- Overlay ---

    @SuppressLint("ClickableViewAccessibility")
    private fun showOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val size = (BubbleView.VIEW_DP * dp).toInt()
        val view =
            BubbleView(this).apply {
                setOnClickListener { onTap() }
                onDiscard = { discardRecording() }
            }
        val params =
            WindowManager
                .LayoutParams(
                    size,
                    size,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.TOP or Gravity.START }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var dragging = false
        var longPressed = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val longPress =
            Runnable {
                if (state == State.RECORDING && !dragging) {
                    longPressed = true
                    discardRecording()
                }
            }

        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    dragging = false
                    longPressed = false
                    handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - touchX
                    val dy = ev.rawY - touchY
                    if (!dragging && abs(dx) + abs(dy) > slop) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        params.x = (startX + dx).toInt()
                        params.y = clampY((startY + dy).toInt())
                        wm.updateViewLayout(v, params)
                        positionFeedback()
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    when {
                        longPressed -> Unit
                        dragging -> snapToSide()
                        // Route taps through performClick so the click and the
                        // accessibility click share one code path.
                        else -> v.performClick()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    if (dragging) snapToSide()
                    true
                }

                else -> false
            }
        }

        val feedback =
            TextView(this).apply {
                textSize = 14f
                setTextColor(0xFFFFFFFF.toInt())
                maxWidth = (screenW * 0.7f).toInt()
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                background =
                    GradientDrawable().apply {
                        cornerRadius = 18 * dp
                        setColor(0xF21B2430.toInt())
                    }
                alpha = 0f
                visibility = View.GONE
            }
        val fParams =
            WindowManager
                .LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.TOP or Gravity.START }

        bubble = view
        bubbleParams = params
        feedbackView = feedback
        feedbackParams = fParams
        placeBubbleFromPrefs(apply = false)
        wm.addView(view, params)
        wm.addView(feedback, fParams)
        positionFeedback()
    }

    private fun bubbleSize() = (BubbleView.VIEW_DP * dp).toInt()

    private fun clampY(y: Int): Int {
        val margin = (MARGIN_DP * dp).toInt()
        return y.coerceIn(margin, (screenH - bubbleSize() - margin).coerceAtLeast(margin))
    }

    private fun placeBubbleFromPrefs(apply: Boolean = true) {
        val params = bubbleParams ?: return
        val endSide = prefs().getBoolean(KEY_BUBBLE_SIDE, true)
        val permille = prefs().getInt(KEY_BUBBLE_Y, 500)
        val margin = (MARGIN_DP * dp).toInt()
        params.x = if (endSide) screenW - bubbleSize() - margin else margin
        params.y = clampY((screenH * permille / 1000) - bubbleSize() / 2)
        if (apply) {
            runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(bubble, params) }
            positionFeedback()
        }
    }

    private fun snapToSide() {
        val params = bubbleParams ?: return
        val endSide = params.x + bubbleSize() / 2 > screenW / 2
        val permille = ((params.y + bubbleSize() / 2) * 1000 / screenH.coerceAtLeast(1)).coerceIn(0, 1000)
        prefs().edit().putBoolean(KEY_BUBBLE_SIDE, endSide).putInt(KEY_BUBBLE_Y, permille).apply()
        placeBubbleFromPrefs()
    }

    private fun removeOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        bubble?.let { runCatching { wm.removeView(it) } }
        feedbackView?.let { runCatching { wm.removeView(it) } }
        bubble = null
        feedbackView = null
        bubbleParams = null
        feedbackParams = null
    }

    /** Places the feedback pill beside the bubble, on the screen-center side. */
    private fun positionFeedback() {
        val view = feedbackView ?: return
        val b = bubbleParams ?: return
        val f = feedbackParams ?: return
        val gap = (FEEDBACK_GAP_DP * dp).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec((screenW * 0.7f).toInt(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val w = view.measuredWidth
        val h = view.measuredHeight
        val onEnd = b.x + bubbleSize() / 2 > screenW / 2
        f.x = if (onEnd) (b.x - w - gap).coerceAtLeast(gap) else (b.x + bubbleSize() + gap).coerceAtMost(screenW - w - gap)
        f.y = (b.y + bubbleSize() / 2 - h / 2).coerceIn(gap, (screenH - h - gap).coerceAtLeast(gap))
        if (view.isAttachedToWindow) {
            runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(view, f) }
        }
    }

    /**
     * Shows a message beside the bubble. [durationMs] 0 keeps it until the next
     * message. [announce] makes TalkBack read it (results and errors); the
     * per-second recording timer is not announced.
     */
    private fun showFeedback(
        text: String,
        durationMs: Long = 2500,
        announce: Boolean = true,
    ) {
        handler.post {
            val view = feedbackView ?: return@post
            view.accessibilityLiveRegion =
                if (announce) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
            val wasVisible = view.visibility == View.VISIBLE && view.alpha > 0.9f
            view.text = text
            positionFeedback()
            handler.removeCallbacks(hideFeedback)
            if (!wasVisible) {
                view.animate().cancel()
                view.visibility = View.VISIBLE
                view.alpha = 0f
                view.animate().alpha(1f).setDuration(120).start()
            }
            if (durationMs > 0) handler.postDelayed(hideFeedback, durationMs)
        }
    }

    private fun haptic(confirm: Boolean) {
        if (!prefs().getBoolean(KEY_HAPTICS, true)) return
        bubble?.performHapticFeedback(if (confirm) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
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
                onLevel = { lvl -> handler.post { if (state == State.RECORDING) bubble?.level = lvl } },
                onLimit = {
                    handler.post {
                        if (state == State.RECORDING) {
                            showFeedback("Reached the ${clock(MAX_PCM_BYTES.toLong() * 1000 / AudioCapture.BYTES_PER_SECOND)} limit. Transcribing.", 3000)
                            stopAndTranscribe()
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

    private fun stopAndTranscribe() {
        handler.removeCallbacks(recordingTicker)
        val c = capture ?: return
        capture = null
        state = State.TRANSCRIBING
        haptic(true)
        showFeedback("Transcribing…", durationMs = 0, announce = true)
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
            state = State.IDLE
            if (message != null) showFeedback(message, durationMs) else hideFeedback.run()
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
                    // The model may have been swapped while we waited.
                    (localTranscriber ?: local).transcribe(samples, SAMPLE_RATE)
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
                val blank = text.isNullOrBlank()
                if (!blank && error == null) {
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
                } else if (blank && error == null && retryNextOnEmpty(provider, usable, index)) {
                    LogStore.add(TAG, "STT ${provider.displayName} returned nothing in ${ms}ms — trying ${usable[index + 1].displayName}")
                    attemptStt(wav, usable, index + 1, sttLanguage, token, fromLocalFallback)
                } else if (switchToBackup(provider, ProviderConfig.Purpose.STT, error, usable, index)) {
                    LogStore.add(TAG, "STT ${provider.displayName} gave up in ${ms}ms: ${SecurePrefs.redact(error ?: "empty transcript")}")
                    attemptStt(wav, usable, index + 1, sttLanguage, token, fromLocalFallback)
                } else {
                    LogStore.add(TAG, "STT ${provider.displayName} failed in ${ms}ms: ${SecurePrefs.redact(error ?: "empty transcript")}")
                    // Failed dictations still get an entry when the audio was
                    // kept, so the user can retry the recording from history.
                    if (pendingRecordingId != null) {
                        record(
                            entry("", provider.name.lowercase(), model, null, index, ms)
                                .copy(failure = SecurePrefs.redact(error ?: "empty transcript").take(200)),
                        )
                    }
                    finish(token, if (blank && error == null) "No speech detected" else "Transcription failed: ${SecurePrefs.redact(error).take(120)}", 5000)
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

    /**
     * Marks [provider] unusable and announces the switch when the failure is one
     * a backup can actually fix (quota or key). True when the caller should
     * retry with the next provider instead of surfacing the error.
     */
    private fun switchToBackup(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        error: String?,
        candidates: List<Provider>,
        index: Int,
    ): Boolean {
        val failure = ProviderHealth.classify(error)
        if (failure == ProviderHealth.Failure.OTHER) return false
        // Block on quota/auth even at the end of the chain: a dry account with
        // nothing to fall back to would otherwise burn a doomed request per
        // dictation and keep showing as usable.
        ProviderHealth.block(prefs(), provider, purpose, error ?: failure.name.lowercase())
        val next = candidates.getOrNull(index + 1) ?: return false
        Log.w(TAG, "${provider.displayName} unusable (${SecurePrefs.redact(error)}) — switching to ${next.displayName}")
        LogStore.add(TAG, "Switch: ${provider.displayName} → ${next.displayName} (${failure.name.lowercase()})")
        showFeedback("${provider.displayName} unavailable. Trying ${next.displayName}…", 0)
        return true
    }

    /**
     * Retries the next chain entry when a provider answered with nothing.
     * Never parks the provider: silence looks the same as a dropped request.
     */
    private fun retryNextOnEmpty(
        provider: Provider,
        candidates: List<Provider>,
        index: Int,
    ): Boolean {
        val next = candidates.getOrNull(index + 1) ?: return false
        LogStore.add(TAG, "Switch: ${provider.displayName} → ${next.displayName} (empty result)")
        showFeedback("${provider.displayName} returned nothing. Trying ${next.displayName}…", 0)
        return true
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
                    if (!cleaned.isNullOrBlank()) {
                        ProviderHealth.clear(prefs(), provider, ProviderConfig.Purpose.CHAT)
                        ProviderHealth.markOk(prefs(), provider, ProviderConfig.Purpose.CHAT)
                        val cleanedEntry =
                            stt.copy(
                                text = cleaned,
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
                        val verdict = CleanupGuard.check(text, cleaned, CleanupGuard.allowedFor(level, tone.isNotBlank()))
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
                            LogStore.add(TAG, "Cleanup ${provider.displayName} OK in ${ms}ms, ${cleaned.length} chars, ${(verdict.changeRatio * 100).toInt()}% changed")
                            deliver(token, cleaned, cleanedEntry, null)
                        }
                    } else if (switchToBackup(provider, ProviderConfig.Purpose.CHAT, result.error, usable, index)) {
                        attemptCleanup(text, prompt, usable, index + 1, stt, token)
                    } else {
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
            val full = listOfNotNull(message, outcomeText).joinToString("\n")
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

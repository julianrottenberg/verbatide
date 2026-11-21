package com.julianrottenberg.verbatide

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView

/**
 * The two overlay windows the dictation service draws: the [BubbleView]
 * button and the message pill beside it. Owns dragging, snapping to a screen
 * edge, the remembered position, rotation, haptics and announcements. All
 * methods run on the main thread.
 *
 * Taps go through [View.performClick], so a finger tap and a TalkBack
 * double-tap reach [onTap] through the same path. A long press while
 * [canDiscard] is true calls [onDiscard].
 */
class BubbleOverlay(
    private val service: AccessibilityService,
    private val prefs: SharedPreferences,
    private val onTap: () -> Unit,
    private val onDiscard: () -> Unit,
    private val canDiscard: () -> Boolean,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val wm get() = service.getSystemService(AccessibilityService.WINDOW_SERVICE) as WindowManager
    private val dp get() = service.resources.displayMetrics.density

    /*
     * The overlay windows fit inside the system bars and the display cutout
     * (see [FIT]), so their coordinates start below the status bar. Bounds
     * are that usable area, not the raw display, so a dragged or restored
     * bubble can never sit under the status bar or the gesture area.
     */
    private val usable: android.graphics.Point
        get() {
            val m = wm.currentWindowMetrics
            val ins = m.windowInsets.getInsetsIgnoringVisibility(FIT)
            return android.graphics.Point(
                (m.bounds.width() - ins.left - ins.right).coerceAtLeast(1),
                (m.bounds.height() - ins.top - ins.bottom).coerceAtLeast(1),
            )
        }
    private val screenW get() = usable.x
    private val screenH get() = usable.y

    private var bubble: BubbleView? = null
    private var message: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var messageParams: WindowManager.LayoutParams? = null

    private val hideMessageRunnable =
        Runnable {
            message
                ?.animate()
                ?.alpha(0f)
                ?.setDuration(180)
                ?.withEndAction { message?.visibility = View.GONE }
                ?.start()
        }

    var mode: BubbleView.Mode
        get() = bubble?.mode ?: BubbleView.Mode.IDLE
        set(value) {
            bubble?.mode = value
        }

    /** Live input level 0..1 while recording. */
    fun setLevel(level: Float) {
        bubble?.level = level
    }

    var visible: Boolean
        get() = bubble?.visibility == View.VISIBLE
        set(value) {
            val view = bubble ?: return
            val vis = if (value) View.VISIBLE else View.GONE
            if (view.visibility == vis) return
            view.visibility = vis
            // The message pill is its own window and stays until its timer
            // ends: hiding it with the bubble meant "it's on the clipboard"
            // vanished in exactly the case it is shown for (no field focused).
        }

    /**
     * Adds the bubble and message windows. Returns false, with nothing left
     * on screen, when the system refuses them: if the accessibility
     * connection is torn down while the service is still connecting, its
     * window token is gone and addView throws BadTokenException. That is not
     * worth crashing the app for, since the service is about to be unbound.
     */
    // Gravity.LEFT, not START, on purpose: x is measured from the physical
    // left edge in every locale, so "moved left/right" stays true in RTL.
    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    fun attach(): Boolean {
        val size = bubbleSize()
        val view =
            BubbleView(service).apply {
                idleAlpha = BubbleLook.idleAlpha(prefs)
                setOnClickListener { onTap() }
                onDiscard = { this@BubbleOverlay.onDiscard() }
                onMove = { move(it) }
            }
        val params =
            WindowManager
                .LayoutParams(
                    size,
                    size,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    fitInsetsTypes = FIT
                }
        view.setOnTouchListener(DragHandler(params))

        val pill =
            TextView(service).apply {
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
        val pillParams =
            WindowManager
                .LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    fitInsetsTypes = FIT
                }

        bubble = view
        bubbleParams = params
        message = pill
        messageParams = pillParams
        placeFromPrefs(apply = false)
        try {
            wm.addView(view, params)
            wm.addView(pill, pillParams)
        } catch (e: WindowManager.BadTokenException) {
            detach()
            return false
        }
        positionMessage()
        prefs.registerOnSharedPreferenceChangeListener(lookListener)
        return true
    }

    fun detach() {
        prefs.unregisterOnSharedPreferenceChangeListener(lookListener)
        handler.removeCallbacksAndMessages(null)
        bubble?.let { runCatching { wm.removeView(it) } }
        message?.let { runCatching { wm.removeView(it) } }
        bubble = null
        message = null
        bubbleParams = null
        messageParams = null
    }

    /** Rotation or a fold: same side, same relative height, inside the new bounds. */
    fun onScreenChanged() {
        message?.maxWidth = (screenW * 0.7f).toInt()
        placeFromPrefs()
    }

    /**
     * Shows [text] beside the bubble. [durationMs] 0 keeps it until the next
     * message. [announce] makes TalkBack read it (results and errors); the
     * per-second recording timer is not announced.
     */
    fun showMessage(
        text: String,
        durationMs: Long = 2500,
        announce: Boolean = true,
        rememberForTalkBack: Boolean = announce,
    ) {
        val view = message ?: return
        if (rememberForTalkBack) bubble?.lastMessage = text
        view.accessibilityLiveRegion =
            if (announce) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
        val wasVisible = view.visibility == View.VISIBLE && view.alpha > 0.9f
        view.text = text
        positionMessage()
        handler.removeCallbacks(hideMessageRunnable)
        if (!wasVisible) {
            view.animate().cancel()
            view.visibility = View.VISIBLE
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(120).start()
        }
        if (durationMs > 0) handler.postDelayed(hideMessageRunnable, durationMs)
    }

    fun hideMessage() = hideMessageRunnable.run()

    fun haptic(confirm: Boolean) {
        if (!prefs.getBoolean(AppPrefs.KEY_HAPTICS, true)) return
        bubble?.performHapticFeedback(if (confirm) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
    }

    /** Accessibility-action movement: other edge, or a tenth of the screen up/down. */
    private fun move(direction: BubbleView.Move) {
        val endSide = prefs.getBoolean(KEY_SIDE_END, true)
        val permille = prefs.getInt(KEY_Y_PERMILLE, 500)
        val edit = prefs.edit()
        when (direction) {
            BubbleView.Move.OTHER_SIDE -> edit.putBoolean(KEY_SIDE_END, !endSide)
            BubbleView.Move.UP -> edit.putInt(KEY_Y_PERMILLE, (permille - 100).coerceIn(0, 1000))
            BubbleView.Move.DOWN -> edit.putInt(KEY_Y_PERMILLE, (permille + 100).coerceIn(0, 1000))
        }
        edit.apply()
        placeFromPrefs()
        // Said through the pill's polite live region (announceForAccessibility
        // is deprecated). Not kept as the bubble's "last message": that is for
        // dictation results. Left and right are physical: the windows use
        // absolute LEFT gravity, so this holds in right-to-left layouts too.
        showMessage(
            when (direction) {
                BubbleView.Move.OTHER_SIDE ->
                    if (endSide) {
                        service.getString(R.string.bubble_moved_left)
                    } else {
                        service.getString(R.string.bubble_moved_right)
                    }
                BubbleView.Move.UP -> service.getString(R.string.bubble_moved_up)
                BubbleView.Move.DOWN -> service.getString(R.string.bubble_moved_down)
            },
            durationMs = 1500,
            rememberForTalkBack = false,
        )
    }

    private fun bubbleSize(): Int = (BubbleView.VIEW_DP * dp * BubbleLook.scale(prefs)).toInt()

    // Held in a field: SharedPreferences keeps listeners only weakly. Size and
    // transparency follow Personalize live, even while the bubble is shown.
    private val lookListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key !in BubbleLook.KEYS) return@OnSharedPreferenceChangeListener
            handler.post {
                val params = bubbleParams ?: return@post
                bubble?.idleAlpha = BubbleLook.idleAlpha(prefs)
                params.width = bubbleSize()
                params.height = bubbleSize()
                placeFromPrefs()
            }
        }

    private fun clampY(y: Int): Int {
        val margin = (MARGIN_DP * dp).toInt()
        return y.coerceIn(margin, (screenH - bubbleSize() - margin).coerceAtLeast(margin))
    }

    private fun placeFromPrefs(apply: Boolean = true) {
        val params = bubbleParams ?: return
        val endSide = prefs.getBoolean(KEY_SIDE_END, true)
        val permille = prefs.getInt(KEY_Y_PERMILLE, 500)
        val margin = (MARGIN_DP * dp).toInt()
        params.x = if (endSide) screenW - bubbleSize() - margin else margin
        params.y = clampY((screenH * permille / 1000) - bubbleSize() / 2)
        if (apply) {
            bubble?.let { runCatching { wm.updateViewLayout(it, params) } }
            positionMessage()
        }
    }

    private fun snapToSide() {
        val params = bubbleParams ?: return
        val endSide = params.x + bubbleSize() / 2 > screenW / 2
        val permille = ((params.y + bubbleSize() / 2) * 1000 / screenH.coerceAtLeast(1)).coerceIn(0, 1000)
        prefs.edit().putBoolean(KEY_SIDE_END, endSide).putInt(KEY_Y_PERMILLE, permille).apply()
        placeFromPrefs()
    }

    /** The pill sits beside the bubble, on the side facing the screen center. */
    private fun positionMessage() {
        val view = message ?: return
        val b = bubbleParams ?: return
        val f = messageParams ?: return
        val gap = (GAP_DP * dp).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec((screenW * 0.7f).toInt(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val w = view.measuredWidth
        val h = view.measuredHeight
        val onEnd = b.x + bubbleSize() / 2 > screenW / 2
        f.x = if (onEnd) (b.x - w - gap).coerceAtLeast(gap) else (b.x + bubbleSize() + gap).coerceAtMost(screenW - w - gap)
        f.y = (b.y + bubbleSize() / 2 - h / 2).coerceIn(gap, (screenH - h - gap).coerceAtLeast(gap))
        if (view.isAttachedToWindow) runCatching { wm.updateViewLayout(view, f) }
    }

    /** Drag to move (snaps to the nearest edge), tap to click, hold to discard. */
    private inner class DragHandler(
        private val params: WindowManager.LayoutParams,
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        // Holding arms a discard that happens on release; sliding away keeps
        // the recording (the rules live in BubbleGesture, which is tested).
        private val gesture =
            BubbleGesture(
                slopPx = ViewConfiguration.get(service).scaledTouchSlop.toFloat(),
                holdMs = maxOf(ViewConfiguration.getLongPressTimeout().toLong(), HOLD_TO_DISCARD_MS),
            )
        private val holdCheck =
            Runnable {
                if (gesture.onHoldElapsed(SystemClock.uptimeMillis(), canDiscard()) == BubbleGesture.Result.ARMED) {
                    haptic(confirm = false)
                    showMessage(service.getString(R.string.bubble_release_to_discard), durationMs = 0, announce = true, rememberForTalkBack = false)
                }
            }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(
            v: View,
            ev: MotionEvent,
        ): Boolean =
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    gesture.onDown(ev.rawX, ev.rawY, SystemClock.uptimeMillis())
                    handler.postDelayed(holdCheck, maxOf(ViewConfiguration.getLongPressTimeout().toLong(), HOLD_TO_DISCARD_MS))
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (gesture.onMove(ev.rawX, ev.rawY) == BubbleGesture.Result.DISARMED) hideMessage()
                    if (gesture.dragging) {
                        handler.removeCallbacks(holdCheck)
                        params.x = (startX + ev.rawX - touchX).toInt()
                        params.y = clampY((startY + ev.rawY - touchY).toInt())
                        runCatching { wm.updateViewLayout(v, params) }
                        positionMessage()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(holdCheck)
                    when (gesture.onUp(canDiscard())) {
                        BubbleGesture.Result.DISCARD -> {
                            hideMessage()
                            onDiscard()
                        }
                        BubbleGesture.Result.DRAG_END -> snapToSide()
                        BubbleGesture.Result.TAP -> v.performClick()
                        else -> hideMessage()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(holdCheck)
                    when (gesture.onCancel()) {
                        BubbleGesture.Result.DISARMED -> hideMessage()
                        BubbleGesture.Result.DRAG_END -> snapToSide()
                        else -> Unit
                    }
                    true
                }
                else -> false
            }
    }

    companion object {
        /** How long the bubble must be held before releasing discards the recording. */
        private const val HOLD_TO_DISCARD_MS = 800L
        private const val MARGIN_DP = 8
        private const val GAP_DP = 4
        private const val KEY_SIDE_END = "bubble_side_end"
        private const val KEY_Y_PERMILLE = "bubble_y_permille"
        private val FIT = android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
    }
}

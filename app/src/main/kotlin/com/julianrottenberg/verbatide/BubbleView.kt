package com.julianrottenberg.verbatide

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.min

/**
 * The floating dictation button.
 *
 * Idle: dark disc with a microphone. Recording: red disc with a stop square
 * and a ring whose width follows the live input level, so the user can see the
 * mic hears them. Working: brand-green disc with a spinning arc.
 *
 * State is never color-only: the icon changes shape (mic / stop / arc) and the
 * view exposes contentDescription + stateDescription and a real click action,
 * so TalkBack and Switch Access can start, stop and cancel dictation. The old
 * bubble handled raw touches only, so a TalkBack double-tap did nothing.
 */
class BubbleView(
    context: Context,
) : View(context) {
    enum class Mode { IDLE, RECORDING, WORKING }

    var mode: Mode = Mode.IDLE
        set(value) {
            if (field == value) return
            field = value
            level = 0f
            displayedLevel = 0f
            updateSpinner()
            updateAccessibility()
            updateAlpha()
            invalidate()
        }

    /**
     * Opacity while idle, from [BubbleLook]. Recording and transcribing are
     * always opaque, so the state stays visible over any app.
     */
    var idleAlpha: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            updateAlpha()
        }

    /** Input level 0..1 while recording; smoothed for drawing. */
    var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            // Fast attack, slow release reads as "listening" rather than flicker.
            displayedLevel = if (field > displayedLevel) field else displayedLevel * 0.85f + field * 0.15f
            invalidate()
        }
    private var displayedLevel = 0f

    /** Extra actions TalkBack offers: discard while recording, cancel while working. */
    var onDiscard: (() -> Unit)? = null

    enum class Move { OTHER_SIDE, UP, DOWN }

    /**
     * The last result or error shown beside the bubble. The message pill is
     * not focusable, so TalkBack users re-hear it by focusing the bubble.
     */
    var lastMessage: String? = null

    /** Moves the bubble without dragging, for TalkBack and Switch Access users. */
    var onMove: ((Move) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outlinePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            color = 0x4DFFFFFF
        }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val arcPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 3f * density
            color = 0xFFFFFFFF.toInt()
        }
    private val mic = ContextCompat.getDrawable(context, R.drawable.ic_mic)!!.mutate()
    private val rect = RectF()
    private var spin = 0f
    private val spinner =
        ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 1000
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                spin = it.animatedValue as Float
                invalidate()
            }
        }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        updateAccessibility()
    }

    private fun updateAlpha() {
        alpha = if (mode == Mode.IDLE) idleAlpha else 1f
    }

    private fun updateSpinner() {
        // ValueAnimator follows the system animator scale; with animations
        // off it ends at once and a static arc remains, which still reads as
        // "working" next to the changed description.
        if (mode == Mode.WORKING) spinner.start() else spinner.cancel()
    }

    private fun updateAccessibility() {
        contentDescription =
            when (mode) {
                Mode.IDLE -> context.getString(R.string.bubble_cd_idle)
                Mode.RECORDING -> context.getString(R.string.bubble_cd_recording)
                Mode.WORKING -> context.getString(R.string.bubble_cd_working)
            }
        stateDescription =
            when (mode) {
                Mode.IDLE -> context.getString(R.string.bubble_state_idle)
                Mode.RECORDING -> context.getString(R.string.bubble_state_recording)
                Mode.WORKING -> context.getString(R.string.bubble_state_working)
            }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        lastMessage?.let { info.hintText = it }
        info.className = "android.widget.Button"
        if (mode == Mode.RECORDING) {
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(R.id.action_discard_recording, context.getString(R.string.bubble_action_discard)),
            )
        }
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(R.id.action_move_other_side, context.getString(R.string.bubble_action_move_other_side)),
        )
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_move_up, context.getString(R.string.bubble_action_move_up)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_move_down, context.getString(R.string.bubble_action_move_down)))
    }

    override fun performAccessibilityAction(
        action: Int,
        arguments: Bundle?,
    ): Boolean {
        if (action == R.id.action_discard_recording && mode == Mode.RECORDING) {
            onDiscard?.invoke()
            return true
        }
        val move =
            when (action) {
                R.id.action_move_other_side -> Move.OTHER_SIDE
                R.id.action_move_up -> Move.UP
                R.id.action_move_down -> Move.DOWN
                else -> null
            }
        if (move != null) {
            // Only report success when something actually moved the bubble.
            val handler = onMove ?: return false
            handler(move)
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onDetachedFromWindow() {
        spinner.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(width, height) / 2f
        // Proportional to the view, so the size setting scales all of it.
        val discR = maxR * DISC_DP / VIEW_DP
        // With animations off (Settings › Accessibility › Remove animations)
        // the ring holds still instead of pulsing with the input level.
        val lvl = if (ValueAnimator.areAnimatorsEnabled()) displayedLevel else 0.5f

        when (mode) {
            Mode.RECORDING -> {
                // Level ring: up to the edge of the view at full level.
                val ringW = (maxR - discR) * (0.25f + 0.75f * lvl)
                ringPaint.color = COLOR_RECORDING
                ringPaint.alpha = (90 + 100 * lvl).toInt()
                ringPaint.strokeWidth = ringW
                canvas.drawCircle(cx, cy, discR + ringW / 2f, ringPaint)
                discPaint.color = COLOR_RECORDING
            }
            Mode.WORKING -> discPaint.color = COLOR_WORKING
            Mode.IDLE -> discPaint.color = COLOR_IDLE
        }
        canvas.drawCircle(cx, cy, discR, discPaint)
        canvas.drawCircle(cx, cy, discR, outlinePaint)

        when (mode) {
            Mode.RECORDING -> {
                val s = discR * 0.62f
                rect.set(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
                canvas.drawRoundRect(rect, 3 * density, 3 * density, iconPaint)
            }
            Mode.WORKING -> {
                val r = discR * 0.55f
                rect.set(cx - r, cy - r, cx + r, cy + r)
                canvas.drawArc(rect, spin, 270f, false, arcPaint)
            }
            Mode.IDLE -> {
                val s = (discR * 1.1f).toInt()
                mic.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
                mic.draw(canvas)
            }
        }
    }

    companion object {
        /**
         * Visible disc at 100 %. The view itself is larger to hold the level
         * ring, and the whole view takes touches. [BubbleLook] scales both;
         * its smallest size still leaves a 48dp touch target.
         */
        const val DISC_DP = 52
        const val VIEW_DP = 76

        // Overlay colors are fixed: the bubble floats over arbitrary apps in
        // either theme, so it carries its own contrast (white icon on a dark or
        // saturated disc, plus a light outline for dark backgrounds).
        private const val COLOR_IDLE = 0xF21B2430.toInt() // Ink
        private const val COLOR_RECORDING = 0xFFC4362C.toInt() // Signal
        private const val COLOR_WORKING = 0xFF1F6F64.toInt() // Tide
    }
}

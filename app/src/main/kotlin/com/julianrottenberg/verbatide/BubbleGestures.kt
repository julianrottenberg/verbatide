package com.julianrottenberg.verbatide

/**
 * What a tap on the bubble means, by dictation state. Pure, so the rules a
 * stray tap can trigger are unit-tested: while transcribing, the first tap
 * only asks and a second one within [confirmMs] cancels. Any state change
 * disarms, so an "arm" left over from one dictation can never let a single
 * tap cancel the next one.
 */
class TapPolicy(
    private val confirmMs: Long,
) {
    enum class Action { START, STOP, ASK_TO_CANCEL, CANCEL }

    private var armedUntil = 0L
    private var armedIn: Any? = null

    /** [dictation] identifies the running dictation (its attempt or state change count). */
    fun onTap(
        state: WhisperAccessibilityService.State,
        dictation: Any,
        now: Long,
    ): Action =
        when (state) {
            WhisperAccessibilityService.State.IDLE -> START.also { disarm() }
            WhisperAccessibilityService.State.RECORDING -> STOP.also { disarm() }
            WhisperAccessibilityService.State.TRANSCRIBING ->
                if (armedIn == dictation && now < armedUntil) {
                    disarm()
                    Action.CANCEL
                } else {
                    armedUntil = now + confirmMs
                    armedIn = dictation
                    Action.ASK_TO_CANCEL
                }
        }

    fun disarm() {
        armedUntil = 0L
        armedIn = null
    }

    private companion object {
        val START = Action.START
        val STOP = Action.STOP
    }
}

/**
 * The bubble's touch gesture as a state machine, separate from the View so
 * it can be tested: a short press is a tap, moving past the touch slop is a
 * drag, and holding for [holdMs] only arms a discard, which happens on
 * release; sliding away after arming keeps the recording.
 */
class BubbleGesture(
    private val slopPx: Float,
    private val holdMs: Long,
) {
    enum class Result { NONE, ARMED, DISARMED, TAP, DRAG_END, DISCARD }

    var dragging = false
        private set
    var armed = false
        private set
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var down = false

    fun onDown(
        x: Float,
        y: Float,
        now: Long,
    ) {
        down = true
        dragging = false
        armed = false
        downAt = now
        downX = x
        downY = y
    }

    /** Called when [holdMs] has passed since the press, if it is still down; [canDiscard] is whether a recording runs. */
    fun onHoldElapsed(
        now: Long,
        canDiscard: Boolean,
    ): Result {
        if (!down || dragging || armed || !canDiscard || now - downAt < holdMs) return Result.NONE
        armed = true
        return Result.ARMED
    }

    fun onMove(
        x: Float,
        y: Float,
    ): Result {
        if (!down || dragging) return Result.NONE
        if (kotlin.math.abs(x - downX) + kotlin.math.abs(y - downY) <= slopPx) return Result.NONE
        dragging = true
        if (armed) {
            armed = false
            return Result.DISARMED
        }
        return Result.NONE
    }

    /** [canDiscard] is checked again: the recording may have ended while the finger was down. */
    fun onUp(canDiscard: Boolean): Result {
        if (!down) return Result.NONE
        down = false
        return when {
            armed -> if (canDiscard) Result.DISCARD else Result.NONE
            dragging -> Result.DRAG_END
            else -> Result.TAP
        }.also { armed = false }
    }

    fun onCancel(): Result {
        down = false
        val wasArmed = armed
        armed = false
        return when {
            wasArmed -> Result.DISARMED
            dragging -> Result.DRAG_END
            else -> Result.NONE
        }
    }
}

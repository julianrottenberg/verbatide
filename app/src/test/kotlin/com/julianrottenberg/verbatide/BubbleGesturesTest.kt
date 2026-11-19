package com.julianrottenberg.verbatide

import com.julianrottenberg.verbatide.WhisperAccessibilityService.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapPolicyTest {
    private val policy = TapPolicy(confirmMs = 2_500)

    @Test fun `idle starts and recording stops`() {
        assertEquals(TapPolicy.Action.START, policy.onTap(State.IDLE, 1, now = 0))
        assertEquals(TapPolicy.Action.STOP, policy.onTap(State.RECORDING, 2, now = 100))
    }

    @Test fun `while transcribing the first tap asks and the second cancels`() {
        assertEquals(TapPolicy.Action.ASK_TO_CANCEL, policy.onTap(State.TRANSCRIBING, 3, now = 1_000))
        assertEquals(TapPolicy.Action.CANCEL, policy.onTap(State.TRANSCRIBING, 3, now = 2_000))
    }

    @Test fun `a second tap after the window only asks again`() {
        policy.onTap(State.TRANSCRIBING, 3, now = 1_000)
        assertEquals(TapPolicy.Action.ASK_TO_CANCEL, policy.onTap(State.TRANSCRIBING, 3, now = 4_000))
    }

    @Test fun `an arm from one dictation never lets a single tap cancel the next`() {
        // Asked during dictation A, which then finished on its own.
        policy.onTap(State.TRANSCRIBING, 3, now = 1_000)
        policy.disarm() // the service disarms on every state change
        // Dictation B is transcribing within the old window: one tap only asks.
        assertEquals(TapPolicy.Action.ASK_TO_CANCEL, policy.onTap(State.TRANSCRIBING, 7, now = 2_000))
    }

    @Test fun `even without an explicit disarm, an arm belongs to its own dictation`() {
        policy.onTap(State.TRANSCRIBING, 3, now = 1_000)
        assertEquals(TapPolicy.Action.ASK_TO_CANCEL, policy.onTap(State.TRANSCRIBING, 7, now = 1_500))
    }
}

class BubbleGestureTest {
    private val g = BubbleGesture(slopPx = 10f, holdMs = 800)

    @Test fun `a short press is a tap`() {
        g.onDown(0f, 0f, now = 0)
        assertEquals(BubbleGesture.Result.NONE, g.onHoldElapsed(now = 300, canDiscard = true))
        assertEquals(BubbleGesture.Result.TAP, g.onUp(canDiscard = true))
    }

    @Test fun `holding arms and releasing discards`() {
        g.onDown(0f, 0f, now = 0)
        assertEquals(BubbleGesture.Result.ARMED, g.onHoldElapsed(now = 800, canDiscard = true))
        assertEquals(BubbleGesture.Result.DISCARD, g.onUp(canDiscard = true))
    }

    @Test fun `sliding away after arming keeps the recording`() {
        g.onDown(0f, 0f, now = 0)
        g.onHoldElapsed(now = 800, canDiscard = true)
        assertEquals(BubbleGesture.Result.DISARMED, g.onMove(40f, 0f))
        assertEquals(BubbleGesture.Result.DRAG_END, g.onUp(canDiscard = true))
    }

    @Test fun `nothing is armed when there is no recording to discard`() {
        g.onDown(0f, 0f, now = 0)
        assertEquals(BubbleGesture.Result.NONE, g.onHoldElapsed(now = 900, canDiscard = false))
        assertFalse(g.armed)
        assertEquals(BubbleGesture.Result.TAP, g.onUp(canDiscard = false))
    }

    @Test fun `if the recording ended while held, releasing discards nothing`() {
        g.onDown(0f, 0f, now = 0)
        g.onHoldElapsed(now = 800, canDiscard = true)
        assertEquals(BubbleGesture.Result.NONE, g.onUp(canDiscard = false))
    }

    @Test fun `moving within the touch slop is still a tap, beyond it a drag`() {
        g.onDown(0f, 0f, now = 0)
        g.onMove(5f, 4f)
        assertFalse(g.dragging)
        g.onMove(20f, 0f)
        assertTrue(g.dragging)
        assertEquals(BubbleGesture.Result.NONE, g.onHoldElapsed(now = 900, canDiscard = true))
        assertEquals(BubbleGesture.Result.DRAG_END, g.onUp(canDiscard = true))
    }

    @Test fun `a cancelled touch disarms`() {
        g.onDown(0f, 0f, now = 0)
        g.onHoldElapsed(now = 800, canDiscard = true)
        assertEquals(BubbleGesture.Result.DISARMED, g.onCancel())
    }
}

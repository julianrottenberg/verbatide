package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.BubbleLook
import com.julianrottenberg.verbatide.BubbleView
import com.julianrottenberg.verbatide.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The bubble is the whole dictation UI, and the old version only understood raw
 * touches — so what TalkBack and Switch Access get out of it is the product
 * requirement, not an extra: every mode must announce itself, and starting,
 * stopping, discarding and moving must work without a drag.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class BubbleViewTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun bubble() = BubbleView(ctx)

    private fun nodeOf(view: View): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain().also { view.onInitializeAccessibilityNodeInfo(it) }

    private fun actionIds(view: View): List<Int> = nodeOf(view).actionList.map { it.id }

    @Test
    fun `idle announces start dictation and is ready`() {
        val view = bubble()
        assertEquals(ctx.getString(R.string.bubble_cd_idle), view.contentDescription.toString())
        assertEquals(ctx.getString(R.string.bubble_state_idle), view.stateDescription.toString())
        assertTrue(view.isClickable)
        assertTrue(view.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, view.importantForAccessibility)
    }

    @Test
    fun `recording announces stop and transcribe and says it is recording`() {
        val view = bubble()
        view.mode = BubbleView.Mode.RECORDING
        assertEquals(ctx.getString(R.string.bubble_cd_recording), view.contentDescription.toString())
        assertEquals(ctx.getString(R.string.bubble_state_recording), view.stateDescription.toString())
    }

    @Test
    fun `working announces transcribing so a long wait is visible by ear`() {
        val view = bubble()
        view.mode = BubbleView.Mode.WORKING
        assertEquals(ctx.getString(R.string.bubble_cd_working), view.contentDescription.toString())
        assertEquals(ctx.getString(R.string.bubble_state_working), view.stateDescription.toString())
    }

    @Test
    fun `the node is exposed as a button and repeats the last message as a hint`() {
        val view = bubble()
        view.lastMessage = "Dictation failed: no network"
        val node = nodeOf(view)
        assertEquals("android.widget.Button", node.className.toString())
        assertEquals("Dictation failed: no network", node.hintText.toString())
    }

    @Test
    fun `without a result there is no hint to read out`() {
        assertNull(nodeOf(bubble()).hintText)
    }

    @Test
    fun `move actions are always offered`() {
        val view = bubble()
        val ids = actionIds(view)
        assertTrue(ids.contains(R.id.action_move_other_side))
        assertTrue(ids.contains(R.id.action_move_up))
        assertTrue(ids.contains(R.id.action_move_down))
        assertFalse("discard makes no sense without a recording", ids.contains(R.id.action_discard_recording))
    }

    @Test
    fun `discard is offered while recording and gone again afterwards`() {
        val view = bubble()
        view.mode = BubbleView.Mode.RECORDING
        assertTrue(actionIds(view).contains(R.id.action_discard_recording))

        view.mode = BubbleView.Mode.WORKING
        assertFalse(actionIds(view).contains(R.id.action_discard_recording))
    }

    @Test
    fun `performing the discard action drops the recording`() {
        val view = bubble()
        view.mode = BubbleView.Mode.RECORDING
        var discarded = 0
        view.onDiscard = { discarded++ }

        assertTrue(view.performAccessibilityAction(R.id.action_discard_recording, null))
        assertEquals(1, discarded)
    }

    @Test
    fun `discard does nothing once the bubble left recording`() {
        val view = bubble()
        var discarded = 0
        view.onDiscard = { discarded++ }

        assertFalse(view.performAccessibilityAction(R.id.action_discard_recording, null))
        assertEquals(0, discarded)
    }

    @Test
    fun `each move action moves in its own direction`() {
        val view = bubble()
        val moves = mutableListOf<BubbleView.Move>()
        view.onMove = { moves += it }

        assertTrue(view.performAccessibilityAction(R.id.action_move_other_side, null))
        assertTrue(view.performAccessibilityAction(R.id.action_move_up, null))
        assertTrue(view.performAccessibilityAction(R.id.action_move_down, null))

        assertEquals(
            listOf(BubbleView.Move.OTHER_SIDE, BubbleView.Move.UP, BubbleView.Move.DOWN),
            moves,
        )
    }

    @Test
    fun `a move with nothing listening is not reported as done`() {
        assertFalse(bubble().performAccessibilityAction(R.id.action_move_up, null))
    }

    @Test
    fun `an action the bubble does not own falls through to View`() {
        // Long-click is View's to answer, and the bubble never enables it.
        assertFalse(
            bubble().performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK.id, null),
        )
    }

    @Test
    fun `the touch target is at least 48 dp at the smallest size`() {
        val density = ctx.resources.displayMetrics.density
        val target = 48 * density
        assertTrue("view size ${BubbleView.VIEW_DP}dp", BubbleView.VIEW_DP * density >= target)
        assertTrue("disc size ${BubbleView.DISC_DP}dp", BubbleView.DISC_DP * density >= target)

        // Laid out the way BubbleOverlay does it, at the smallest size.
        val view = bubble()
        val px = (BubbleView.VIEW_DP * density * BubbleLook.MIN_SIZE / 100f).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, px, px)
        assertTrue(view.width >= target)
        assertTrue(view.height >= target)
    }

    @Test
    fun `transparency applies while idle and the bubble turns solid while it works`() {
        val view = bubble()
        view.idleAlpha = 0.4f
        assertEquals(0.4f, view.alpha, 0f)
        view.mode = BubbleView.Mode.RECORDING
        assertEquals(1f, view.alpha, 0f)
        view.mode = BubbleView.Mode.WORKING
        assertEquals(1f, view.alpha, 0f)
        view.mode = BubbleView.Mode.IDLE
        assertEquals(0.4f, view.alpha, 0f)
        // A change while recording waits for idle.
        view.mode = BubbleView.Mode.RECORDING
        view.idleAlpha = 0.7f
        assertEquals(1f, view.alpha, 0f)
        view.mode = BubbleView.Mode.IDLE
        assertEquals(0.7f, view.alpha, 0f)
    }

    @Test
    fun `the input level is clamped to the meter range`() {
        val view = bubble()
        view.level = 1.7f
        assertEquals(1f, view.level, 0f)
        view.level = -0.3f
        assertEquals(0f, view.level, 0f)
        view.level = 0.42f
        assertEquals(0.42f, view.level, 0f)
    }

    @Test
    fun `switching mode resets the level so a new take starts from silence`() {
        val view = bubble()
        view.mode = BubbleView.Mode.RECORDING
        view.level = 0.8f
        view.mode = BubbleView.Mode.WORKING
        assertEquals(0f, view.level, 0f)
    }

    @Test
    fun `setting the same mode leaves the level of the running take alone`() {
        val view = bubble()
        view.mode = BubbleView.Mode.RECORDING
        view.level = 0.6f
        view.mode = BubbleView.Mode.RECORDING
        assertEquals(0.6f, view.level, 0f)
    }

}

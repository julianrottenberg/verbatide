package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Size and transparency of the bubble: defaults, the old switch, and values out of range. */
class BubbleLookTest {
    @Test fun `a new install gets the standard, opaque bubble`() {
        val prefs = FakePrefs()
        assertEquals(100, BubbleLook.sizePct(prefs))
        assertEquals(0, BubbleLook.transparencyPct(prefs))
        assertEquals(1f, BubbleLook.idleAlpha(prefs), 0f)
    }

    @Test fun `the old larger switch keeps its size until a size is chosen`() {
        val prefs = FakePrefs(mapOf(BubbleLook.KEY_LEGACY_LARGE to true))
        assertEquals(BubbleLook.LEGACY_LARGE_SIZE, BubbleLook.sizePct(prefs))

        BubbleLook.setSize(prefs, 80)
        assertEquals(80, BubbleLook.sizePct(prefs))
        assertFalse("only one key decides the size", prefs.contains(BubbleLook.KEY_LEGACY_LARGE))
    }

    @Test fun `stored values are snapped to the step and kept in range`() {
        val prefs = FakePrefs()
        BubbleLook.setSize(prefs, 83)
        assertEquals(85, prefs.getInt(BubbleLook.KEY_SIZE, 0))
        BubbleLook.setSize(prefs, 10)
        assertEquals(BubbleLook.MIN_SIZE, prefs.getInt(BubbleLook.KEY_SIZE, 0))
        BubbleLook.setTransparency(prefs, 99)
        assertEquals(BubbleLook.MAX_TRANSPARENCY, prefs.getInt(BubbleLook.KEY_TRANSPARENCY, 0))
    }

    @Test fun `an out of range value from an import is clamped when read`() {
        val prefs = FakePrefs(mapOf(BubbleLook.KEY_SIZE to 900, BubbleLook.KEY_TRANSPARENCY to -20))
        assertEquals(BubbleLook.MAX_SIZE, BubbleLook.sizePct(prefs))
        assertEquals(0, BubbleLook.transparencyPct(prefs))
        prefs.edit().putInt(BubbleLook.KEY_TRANSPARENCY, 100).apply()
        assertEquals("never fully invisible", 1f - BubbleLook.MAX_TRANSPARENCY / 100f, BubbleLook.idleAlpha(prefs), 1e-6f)
    }

    @Test fun `the smallest size is still a 48 dp touch target`() {
        assertTrue(BubbleView.VIEW_DP * BubbleLook.MIN_SIZE / 100f >= 48f)
        assertTrue(BubbleLook.DEF_SIZE in BubbleLook.MIN_SIZE..BubbleLook.MAX_SIZE)
        assertEquals(0, BubbleLook.LEGACY_LARGE_SIZE % BubbleLook.STEP)
    }
}

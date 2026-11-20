package com.julianrottenberg.verbatide

import android.content.SharedPreferences
import kotlin.math.roundToInt

/**
 * How big and how see-through the floating bubble is (Personalize ›
 * Dictation bubble). Both are whole percentages in steps of [STEP]. Reads
 * clamp to the allowed range, so an imported or hand-edited value outside it
 * still gives a usable bubble.
 *
 * Transparency applies only while the bubble waits. Recording and
 * transcribing are always drawn opaque, so the user can see that it listens.
 */
object BubbleLook {
    const val KEY_SIZE = "bubble_size_pct"
    const val KEY_TRANSPARENCY = "bubble_transparency_pct"

    /** Before 0.13 the size was a "Larger bubble" switch; read while no size is stored. */
    const val KEY_LEGACY_LARGE = "bubble_large"

    const val STEP = 5

    /** 65 % of the 76 dp view is still a 48 dp touch target. */
    const val MIN_SIZE = 65
    const val MAX_SIZE = 150
    const val DEF_SIZE = 100

    /** What the old "Larger bubble" switch gave. */
    const val LEGACY_LARGE_SIZE = 135

    /** Beyond 80 % the idle bubble is too faint to find again. */
    const val MAX_TRANSPARENCY = 80
    const val DEF_TRANSPARENCY = 0

    /** Changing any of these changes the bubble on screen. */
    val KEYS = setOf(KEY_SIZE, KEY_TRANSPARENCY, KEY_LEGACY_LARGE)

    fun sizePct(prefs: SharedPreferences): Int {
        val pct =
            when {
                prefs.contains(KEY_SIZE) -> prefs.getInt(KEY_SIZE, DEF_SIZE)
                prefs.getBoolean(KEY_LEGACY_LARGE, false) -> LEGACY_LARGE_SIZE
                else -> DEF_SIZE
            }
        return pct.coerceIn(MIN_SIZE, MAX_SIZE)
    }

    fun transparencyPct(prefs: SharedPreferences): Int = prefs.getInt(KEY_TRANSPARENCY, DEF_TRANSPARENCY).coerceIn(0, MAX_TRANSPARENCY)

    fun scale(prefs: SharedPreferences): Float = sizePct(prefs) / 100f

    /** View alpha while idle. */
    fun idleAlpha(prefs: SharedPreferences): Float = alphaFor(transparencyPct(prefs))

    fun alphaFor(transparencyPct: Int): Float = 1f - transparencyPct.coerceIn(0, MAX_TRANSPARENCY) / 100f

    /** Stores a size; the old switch is dropped so only one key decides. */
    fun setSize(
        prefs: SharedPreferences,
        pct: Int,
    ) {
        prefs.edit().putInt(KEY_SIZE, snap(pct, MIN_SIZE, MAX_SIZE)).remove(KEY_LEGACY_LARGE).apply()
    }

    fun setTransparency(
        prefs: SharedPreferences,
        pct: Int,
    ) {
        prefs.edit().putInt(KEY_TRANSPARENCY, snap(pct, 0, MAX_TRANSPARENCY)).apply()
    }

    internal fun snap(
        pct: Int,
        min: Int,
        max: Int,
    ): Int = ((pct.toFloat() / STEP).roundToInt() * STEP).coerceIn(min, max)
}

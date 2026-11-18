package com.julianrottenberg.verbatide

import java.text.Normalizer
import java.util.Locale

/**
 * Checks a cleanup result against the transcript it came from and rejects it
 * when the model changed more of the speaker's words than the cleanup level
 * allows. A rejected cleanup is never inserted: the raw transcript is used
 * instead and the history entry says why.
 *
 * Measured on words only: punctuation, capitalization, spacing, line breaks
 * and filler sounds are normalized away first, so "um so i think" vs "So, I
 * think" is zero change. The distance is a word-level Levenshtein distance
 * (a replaced word counts once), divided by the transcript's word count.
 */
object CleanupGuard {
    sealed interface Verdict {
        val changeRatio: Double

        data class Accept(
            override val changeRatio: Double,
        ) : Verdict

        data class Reject(
            override val changeRatio: Double,
            val allowed: Double,
        ) : Verdict {
            val percent: Int get() = (changeRatio * 100).toInt()
        }
    }

    /** Fillers the light levels may drop; removing them is never a change. */
    private val FILLERS =
        setOf(
            "um", "umm", "uh", "uhh", "uhm", "er", "erm", "ah", "hmm", "hm", "mm", "mhm",
            "äh", "ähm", "öh", "öhm", "ehm", "eh", "euh", "eto", "ano",
        )

    /** Share of words a per-app tone may change on top of the level (email adds greetings). */
    const val TONE_MAX_CHANGE = 0.6

    fun allowedFor(
        level: CleanupLevel,
        hasTone: Boolean,
    ): Double = if (hasTone) maxOf(level.maxChange, TONE_MAX_CHANGE) else level.maxChange

    fun check(
        transcript: String,
        cleaned: String,
        maxChange: Double,
    ): Verdict {
        val a = words(transcript)
        val b = words(cleaned)
        if (a.isEmpty()) return Verdict.Accept(0.0)
        val distance = levenshtein(a, b)
        val ratio = distance.toDouble() / a.size
        // At least one word may change even in a three-word dictation, or a
        // single fixed mishearing ("their" -> "there") would fail Light.
        val allowedEdits = maxOf(1.0, maxChange * a.size)
        return if (distance <= allowedEdits) Verdict.Accept(ratio) else Verdict.Reject(ratio, maxChange)
    }

    /** Lowercased word tokens without punctuation, accents folded, fillers removed. */
    internal fun words(text: String): List<String> {
        val folded =
            Normalizer
                .normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKC)
                // Apostrophes join contractions ("they're" stays one token).
                .replace('’', '\'')
        return folded
            .split(Regex("[^\\p{L}\\p{N}']+"))
            .map { it.trim('\'') }
            .filter { it.isNotEmpty() && it !in FILLERS }
    }

    internal fun levenshtein(
        a: List<String>,
        b: List<String>,
    ): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var prev = IntArray(b.size + 1) { it }
        var cur = IntArray(b.size + 1)
        for (i in 1..a.size) {
            cur[0] = i
            for (j in 1..b.size) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[b.size]
    }
}

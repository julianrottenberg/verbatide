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
        keepFillers: Boolean = false,
    ): Verdict {
        val a = words(transcript, dropFillers = !keepFillers)
        val b = words(cleaned, dropFillers = !keepFillers)
        if (a.isEmpty()) {
            // Nothing but fillers or punctuation was said. The only acceptable
            // answer is one that also says nothing; anything else is the model
            // inventing text (or answering a question it imagined).
            return if (b.isEmpty()) Verdict.Accept(0.0) else Verdict.Reject(1.0, maxChange)
        }
        val distance = weightedDistance(a, b)
        val ratio = distance / a.size
        // Facts no cleanup level may change, however small the edit looks.
        if (!keepsFacts(a, b)) return Verdict.Reject(maxOf(ratio, 1.0 / a.size), maxChange)
        // No free edit: "yes" -> "no" in a one-word dictation is a 100% change.
        // A respelled near-match only costs SIMILAR_COST, which is what lets a
        // short dictation's single fixed mishearing ("their" -> "there") pass.
        return if (distance <= maxChange * a.size + 1e-9) Verdict.Accept(ratio) else Verdict.Reject(ratio, maxChange)
    }

    /** Guard for a cleanup level: Exact keeps fillers, every other level may drop them. */
    fun check(
        transcript: String,
        cleaned: String,
        level: CleanupLevel,
        hasTone: Boolean,
    ): Verdict = check(transcript, cleaned, allowedFor(level, hasTone), keepFillers = level == CleanupLevel.EXACT)

    /** Cost of replacing a word with a respelling of itself (their/there, gonna/going). */
    internal const val SIMILAR_COST = 0.25

    private val NEGATIONS = setOf("not", "no", "never", "nicht", "kein", "keine", "nie", "nein", "non", "pas", "jamais", "nunca")

    /**
     * Negations that always carry meaning. "no" and "nein" are left out: they
     * are also interjections ("no wait, Wednesday") that Standard may drop when
     * applying a self-correction.
     */
    private val HARD_NEGATIONS = setOf("not", "never", "nicht", "kein", "keine", "nie", "nunca", "jamais")

    private fun hardNegation(w: String) = w in HARD_NEGATIONS || w.endsWith("n't") || w in CONTRACTED_NEG

    /**
     * Every number the speaker said is still there (digits may be added, e.g.
     * "five" -> "5"), and the number of negations is unchanged. A cleanup that
     * turns "meet at 15" into "meet at 16" or drops a "not" is rejected at
     * every level, including Polished and Custom.
     */
    internal fun keepsFacts(
        a: List<String>,
        b: List<String>,
    ): Boolean {
        val numbersB = b.filter { w -> w.any(Char::isDigit) }.groupingBy { it }.eachCount()
        val numbersA = a.filter { w -> w.any(Char::isDigit) }.groupingBy { it }.eachCount()
        if (numbersA.any { (n, count) -> (numbersB[n] ?: 0) < count }) return false
        return a.count(::hardNegation) == b.count(::hardNegation)
    }

    private fun negated(w: String) = w in NEGATIONS || w.endsWith("n't") || w in CONTRACTED_NEG

    /** Contractions transcribed without the apostrophe. */
    private val CONTRACTED_NEG = setOf("dont", "cant", "wont", "isnt", "arent", "wasnt", "werent", "didnt", "doesnt", "couldnt", "shouldnt", "wouldnt", "hasnt", "havent")

    /**
     * Substitution cost between two different words. Numbers and negations are
     * facts: changing either is always a full edit, however similar the
     * spelling ("15" vs "16", "can" vs "can't"). Otherwise words within half
     * their length in character edits count as a respelling.
     */
    internal fun substitutionCost(
        x: String,
        y: String,
    ): Double {
        if (x == y) return 0.0
        if (x.any(Char::isDigit) || y.any(Char::isDigit)) return 1.0
        if (negated(x) != negated(y)) return 1.0
        val d = charDistance(x, y)
        return if (d.toDouble() / maxOf(x.length, y.length) <= 0.5) SIMILAR_COST else 1.0
    }

    internal fun weightedDistance(
        a: List<String>,
        b: List<String>,
    ): Double {
        if (a.isEmpty()) return b.size.toDouble()
        if (b.isEmpty()) return a.size.toDouble()
        var prev = DoubleArray(b.size + 1) { it.toDouble() }
        var cur = DoubleArray(b.size + 1)
        for (i in 1..a.size) {
            cur[0] = i.toDouble()
            for (j in 1..b.size) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + substitutionCost(a[i - 1], b[j - 1]))
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[b.size]
    }

    private fun charDistance(
        x: String,
        y: String,
    ): Int {
        var prev = IntArray(y.length + 1) { it }
        var cur = IntArray(y.length + 1)
        for (i in 1..x.length) {
            cur[0] = i
            for (j in 1..y.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[y.length]
    }

    /** Lowercased word tokens without punctuation, accents folded; fillers removed unless kept. */
    internal fun words(
        text: String,
        dropFillers: Boolean = true,
    ): List<String> {
        val folded =
            Normalizer
                .normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKC)
                // Apostrophes join contractions ("they're" stays one token).
                .replace('\u2019', '\'')
        return folded
            .split(Regex("[^\\p{L}\\p{N}']+"))
            .map { it.trim('\'') }
            .filter { it.isNotEmpty() && (!dropFillers || it !in FILLERS) }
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

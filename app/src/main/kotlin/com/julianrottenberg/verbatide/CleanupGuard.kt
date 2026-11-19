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
        // Numbers are compared as values on both sides, so writing "twenty
        // one" as "21" (or "2,000" as "2000") is not a change.
        val a = NumberWords.canonical(words(transcript, dropFillers = !keepFillers))
        val b = NumberWords.canonical(words(cleaned, dropFillers = !keepFillers))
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

    /**
     * Negation words the guard counts, for the languages it knows: English,
     * German, French, Spanish, Italian, Portuguese, Dutch, Polish, Swedish,
     * Danish, Norwegian, Russian, Ukrainian and Bulgarian. Words that are
     * also something else in a supported language are left out ("nu" is
     * "now" in Dutch and Swedish, "ei" an egg in German, French "ne" is
     * optional in speech, so a cleanup that restores it would look like an
     * added negation).
     */
    private val NEGATIONS =
        setOf(
            "not", "no", "never", "nicht", "kein", "keine", "nie", "nein", "non", "pas", "jamais", "nunca",
            "não", "niet", "nooit", "geen", "nigdy", "inte", "aldrig", "ikke", "aldri",
            "не", "нет", "никогда", "ні", "ніколи", "никога",
        )

    /**
     * Negations that always carry meaning. "no" and "nein" are left out: they
     * are also interjections ("no wait, Wednesday") that Standard may drop when
     * applying a self-correction.
     */
    private val HARD_NEGATIONS =
        setOf(
            "not", "never", "nicht", "kein", "keine", "nie", "nunca", "jamais",
            "niet", "nooit", "geen", "nigdy", "inte", "aldrig", "ikke", "aldri", "не", "никогда", "ніколи", "никога",
        )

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
        // Every number the speaker said must still be there. Both sides are
        // canonical ([NumberWords.canonical]): "fifteen" and "15" are the
        // same token, so a number may change form but not disappear or change.
        val numbersB = numberForms(b).groupingBy { it }.eachCount()
        val numbersA = a.filter { w -> w.any(Char::isDigit) }.groupingBy { it }.eachCount()
        if (numbersA.any { (n, count) -> (numbersB[n] ?: 0) < count }) return false
        return a.count(::hardNegation) == b.count(::hardNegation)
    }

    /** Digit tokens as written, plus the leading digits of tokens like "5pm" or "15th". */
    private fun numberForms(words: List<String>): List<String> =
        words.filter { it.any(Char::isDigit) }.flatMap { w ->
            val lead = w.takeWhile(Char::isDigit)
            if (lead.isNotEmpty() && lead != w) listOf(w, lead) else listOf(w)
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
        // The edit distance is at least the length difference: past half the
        // longer word it cannot be a respelling, so skip the character DP.
        if (kotlin.math.abs(x.length - y.length) * 2 > maxOf(x.length, y.length)) return 1.0
        val d = charDistance(x, y)
        return if (d.toDouble() / maxOf(x.length, y.length) <= 0.5) SIMILAR_COST else 1.0
    }

    internal fun weightedDistance(
        a: List<String>,
        b: List<String>,
    ): Double {
        if (a.isEmpty()) return b.size.toDouble()
        if (b.isEmpty()) return a.size.toDouble()
        // Words as ids, and each distinct pair costed once: a 2,000-word
        // transcript has millions of DP cells but far fewer distinct pairs,
        // and substitutionCost runs a character-level DP of its own.
        val ids = HashMap<String, Int>()
        val ia = IntArray(a.size) { ids.getOrPut(a[it]) { ids.size } }
        val ib = IntArray(b.size) { ids.getOrPut(b[it]) { ids.size } }
        val words = arrayOfNulls<String>(ids.size)
        ids.forEach { (w, id) -> words[id] = w }
        val costs = HashMap<Long, Double>()

        fun cost(
            x: Int,
            y: Int,
        ): Double =
            if (x == y) {
                0.0
            } else {
                costs.getOrPut((x.toLong() shl 32) or y.toLong()) { substitutionCost(words[x]!!, words[y]!!) }
            }
        var prev = DoubleArray(b.size + 1) { it.toDouble() }
        var cur = DoubleArray(b.size + 1)
        for (i in 1..a.size) {
            cur[0] = i.toDouble()
            for (j in 1..b.size) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost(ia[i - 1], ib[j - 1]))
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

/**
 * Cardinal numbers written as words, in English and German, read as values
 * so the guard can protect them like digits. Runs of number words form one
 * number ("twenty one", "one hundred and five", "zwei tausend"); German
 * compounds are one word ("einundzwanzig"). A lone "one" and the German
 * articles ("ein", "eine") are not counted: they are mostly not numbers
 * ("no one", "ein Termin"), and treating them as facts would reject good
 * cleanups.
 */
internal object NumberWords {
    private val SMALL =
        mapOf(
            "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
            "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
            "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
            "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
            "null" to 0, "eins" to 1, "zwei" to 2, "drei" to 3, "vier" to 4, "fünf" to 5, "sechs" to 6, "sieben" to 7,
            "acht" to 8, "neun" to 9, "zehn" to 10, "elf" to 11, "zwölf" to 12, "dreizehn" to 13, "vierzehn" to 14,
            "fünfzehn" to 15, "sechzehn" to 16, "siebzehn" to 17, "achtzehn" to 18, "neunzehn" to 19,
            "zwanzig" to 20, "dreißig" to 30, "vierzig" to 40, "fünfzig" to 50, "sechzig" to 60, "siebzig" to 70, "achtzig" to 80, "neunzig" to 90,
        )
    private val SCALES = mapOf("hundred" to 100, "hundert" to 100, "thousand" to 1000, "tausend" to 1000, "million" to 1_000_000, "millionen" to 1_000_000)
    private val GERMAN_UNITS = mapOf("ein" to 1, "zwei" to 2, "drei" to 3, "vier" to 4, "fünf" to 5, "sechs" to 6, "sieben" to 7, "acht" to 8, "neun" to 9)
    private val GERMAN_TENS = mapOf("zwanzig" to 20, "dreißig" to 30, "vierzig" to 40, "fünfzig" to 50, "sechzig" to 60, "siebzig" to 70, "achtzig" to 80, "neunzig" to 90)
    private val GERMAN_COMPOUND = Regex("^(ein|zwei|drei|vier|fünf|sechs|sieben|acht|neun)und(zwanzig|dreißig|vierzig|fünfzig|sechzig|siebzig|achtzig|neunzig)$")

    private fun small(w: String): Int? =
        SMALL[w] ?: GERMAN_COMPOUND.find(w)?.let { GERMAN_UNITS.getValue(it.groupValues[1]) + GERMAN_TENS.getValue(it.groupValues[2]) }

    private fun isNumberWord(w: String) = small(w) != null || w in SCALES

    /**
     * [words] with every run of number words replaced by its value, and runs
     * of digit tokens joined ("2,000" arrives as "2" "000"), so both sides of
     * a comparison spell numbers the same way.
     */
    fun canonical(words: List<String>): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val w = words[i]
            if (w.all(Char::isDigit) && w.isNotEmpty()) {
                val joined = StringBuilder(w)
                var j = i + 1
                while (j < words.size && words[j].isNotEmpty() && words[j].all(Char::isDigit)) joined.append(words[j++])
                out += joined.toString()
                i = j
                continue
            }
            val (end, value) = run(words, i)
            if (value != null) {
                out += value.toString()
                i = end
            } else {
                out += w
                i++
            }
        }
        return out
    }

    /**
     * The number-word run starting at [start]: the index after it and its
     * value, or a null value when none starts there (or it is a lone "one").
     */
    private fun run(
        words: List<String>,
        start: Int,
    ): Pair<Int, Long?> {
        if (!isNumberWord(words[start])) return start + 1 to null
        var j = start
        val run = ArrayList<String>()
        while (j < words.size) {
            val w = words[j]
            if (isNumberWord(w)) {
                run += w
                j++
            } else if ((w == "and" || w == "und") && run.isNotEmpty() && j + 1 < words.size && isNumberWord(words[j + 1])) {
                j++
            } else {
                break
            }
        }
        if (run.size == 1 && run[0] == "one") return start + 1 to null
        return j to value(run)
    }

    private fun value(run: List<String>): Long? {
        var total = 0L
        var current = 0L
        for (w in run) {
            val s = small(w)
            when {
                s != null -> current += s
                w in SCALES -> {
                    val scale = SCALES.getValue(w)
                    if (scale == 100) {
                        current = (if (current == 0L) 1L else current) * 100
                    } else {
                        total += (if (current == 0L) 1L else current) * scale
                        current = 0
                    }
                }
                else -> return null
            }
        }
        return total + current
    }
}

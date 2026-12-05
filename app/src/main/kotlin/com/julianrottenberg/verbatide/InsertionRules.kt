package com.julianrottenberg.verbatide

/**
 * The decisions behind [TextInjector], free of Android types so they are
 * unit-tested: which fields count as text inputs, when a field may be filled
 * without the clipboard, where text goes relative to the caret, and when
 * "delete that" may remove text.
 */
object InsertionRules {
    /** "Can take text"; password fields never qualify. */
    fun isTextInput(
        isPassword: Boolean,
        isEditable: Boolean,
        className: String,
        hasSetText: Boolean,
        hasPasteAction: Boolean,
    ): Boolean {
        if (isPassword) return false
        return isEditable ||
            className.contains("EditText") ||
            className.contains("TerminalView") ||
            hasSetText ||
            hasPasteAction
    }

    /**
     * What the field really holds, judged from what its accessibility node
     * reports: "" for an empty field, null when the reported text may be a
     * placeholder rather than the field's content, else that text.
     *
     * Android reports an empty field's hint as its text. A plain EditText
     * flags that ([showingHint]) and names the [hint], but not every app does:
     * WhatsApp's message box reports "Message" ("Nachricht") with neither, and
     * the dictation went in after it. What gives such a field away is the
     * caret: a View reports a selection only when its real text is not empty,
     * so text without one cannot be taken for the field's content; equal to
     * the [hint], it is the hint. With a caret the text is real, even when it
     * reads like the hint: the user typed it.
     */
    fun fieldText(
        text: CharSequence?,
        hint: CharSequence?,
        showingHint: Boolean,
        selectionStart: Int,
        selectionEnd: Int,
    ): String? {
        if (showingHint || text.isNullOrEmpty()) return ""
        val shown = text.toString()
        if (selectionStart >= 0 && selectionEnd >= 0) return shown
        return if (!hint.isNullOrBlank() && shown == hint.toString()) "" else null
    }

    /**
     * True when the text can go in with ACTION_SET_TEXT, without touching the
     * clipboard: an empty field (or one showing just its hint), or a plain
     * native field. Setting the text rewrites the whole field, so a non-empty
     * field qualifies only when nothing can be lost by that: no formatting the
     * accessibility layer exposes (links, @mentions), a known caret, and not a
     * web page, where an editor can hold rich text the node does not show.
     * Everything else still goes through a paste.
     */
    fun canFillDirectly(
        hasSetText: Boolean,
        showingHint: Boolean,
        current: CharSequence?,
        hasFormatting: Boolean = false,
        caretKnown: Boolean = true,
        inWebContent: Boolean = false,
    ): Boolean =
        hasSetText &&
            (showingHint || current.isNullOrEmpty() || (!hasFormatting && caretKnown && !inWebContent))

    /**
     * The field text after inserting [text] at the selection, and the caret
     * after it. A selection replaces the selected text; an unknown or out of
     * range selection means "at the end".
     */
    /**
     * [text] as it should go in at the caret of [current]: with a space in
     * front when it would otherwise run into the previous word ("Thanks,"
     * then "see you" must not become "Thanks,see you"), and one after when it
     * lands right before a word. Nothing is added next to whitespace, before
     * punctuation the dictation starts with, after an opening bracket or a
     * straight quote (which could be either), or in scripts written without
     * spaces (Chinese, Japanese, Thai and their neighbours).
     */
    fun spacedForCaret(
        current: String,
        selectionStart: Int,
        selectionEnd: Int,
        text: String,
    ): String {
        if (text.isBlank()) return text
        val start = selectionStart.takeIf { it in 0..current.length } ?: current.length
        val end = selectionEnd.takeIf { it in 0..current.length } ?: start
        val before = current.getOrNull(minOf(start, end) - 1)
        val after = current.getOrNull(maxOf(start, end))
        val first = text.first()
        val last = text.last()
        val lead =
            before != null &&
                (before.isLetterOrDigit() || before in ENDS_A_WORD) &&
                !first.isWhitespace() &&
                first !in ENDS_A_WORD &&
                !unspacedScript(before) &&
                !unspacedScript(first)
        val trail =
            after != null &&
                after.isLetterOrDigit() &&
                !last.isWhitespace() &&
                last !in OPENS &&
                !unspacedScript(after) &&
                !unspacedScript(last)
        return (if (lead) " " else "") + text + (if (trail) " " else "")
    }

    /** Punctuation that closes a word or sentence: a space goes after it, not before. */
    private const val ENDS_A_WORD = ".,;:!?)]}\u201D\u2019\u00BB\u2026%"

    /** Opening brackets and quotes: the next word follows without a space. */
    private const val OPENS = "([{\u201C\u2018\u00AB\u201E/-"

    private val UNSPACED_SCRIPTS =
        setOf(
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.THAI,
            Character.UnicodeScript.LAO,
            Character.UnicodeScript.KHMER,
            Character.UnicodeScript.MYANMAR,
        )

    private fun unspacedScript(c: Char): Boolean = runCatching { Character.UnicodeScript.of(c.code) in UNSPACED_SCRIPTS }.getOrDefault(false)

    fun insertAtCaret(
        current: String,
        selectionStart: Int,
        selectionEnd: Int,
        text: String,
    ): Pair<String, Int> {
        val start = selectionStart.takeIf { it in 0..current.length } ?: current.length
        val end = selectionEnd.takeIf { it in 0..current.length } ?: start
        val from = minOf(start, end)
        val updated = current.replaceRange(from, maxOf(start, end), text)
        return updated to from + text.length
    }

    /**
     * The range to remove for "delete that": the last occurrence of the
     * inserted text, and only if the caret sits right after it (or the caret
     * is unknown). Otherwise null, so a copy the user typed elsewhere in the
     * field is never removed.
     */
    fun deletionRange(
        current: String,
        inserted: String,
        caret: Int,
    ): IntRange? {
        if (inserted.isBlank()) return null
        val idx = current.lastIndexOf(inserted)
        if (idx < 0) return null
        if (caret >= 0 && caret != idx + inserted.length) return null
        return idx until idx + inserted.length
    }
}

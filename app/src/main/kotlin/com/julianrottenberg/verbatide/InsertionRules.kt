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

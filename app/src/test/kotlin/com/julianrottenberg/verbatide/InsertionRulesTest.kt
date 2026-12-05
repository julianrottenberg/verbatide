package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InsertionRulesTest {
    @Test fun `password fields are never text inputs, whatever else they offer`() {
        assertFalse(InsertionRules.isTextInput(true, true, "android.widget.EditText", hasSetText = true, hasPasteAction = true))
    }

    @Test fun `editable, EditText, terminals and set-text or paste capable nodes are inputs`() {
        assertTrue(InsertionRules.isTextInput(false, true, "android.view.View", false, false))
        assertTrue(InsertionRules.isTextInput(false, false, "android.widget.EditText", false, false))
        assertTrue(InsertionRules.isTextInput(false, false, "com.termux.view.TerminalView", false, false))
        assertTrue(InsertionRules.isTextInput(false, false, "android.webkit.WebView", true, false))
        assertFalse(InsertionRules.isTextInput(false, false, "android.widget.TextView", false, false))
    }

    @Test fun `a hint, flagged or not, is not the field's content`() {
        assertEquals("", InsertionRules.fieldText("Message", "Message", showingHint = true, -1, -1))
        assertEquals("", InsertionRules.fieldText(null, null, showingHint = false, -1, -1))
        assertEquals("", InsertionRules.fieldText("", null, showingHint = false, 0, 0))
        // The hint reported as text without the flag, and without a caret.
        assertEquals("", InsertionRules.fieldText("Nachricht", "Nachricht", showingHint = false, -1, -1))
    }

    @Test fun `text without a caret may be a placeholder, so it is not taken for content`() {
        // WhatsApp's empty message box: its placeholder as text, no flag, no hint, no caret.
        assertNull(InsertionRules.fieldText("Nachricht", null, showingHint = false, -1, -1))
        assertNull(InsertionRules.fieldText("Nachricht", "Nachricht schreiben", showingHint = false, -1, -1))
    }

    @Test fun `text with a caret is the field's content, also when it reads like the hint`() {
        assertEquals("Hi Anna", InsertionRules.fieldText("Hi Anna", "Nachricht", showingHint = false, 7, 7))
        assertEquals("Nachricht", InsertionRules.fieldText("Nachricht", null, showingHint = false, 9, 9))
        // Typed out, the caret at its end or moved back to the start.
        assertEquals("Nachricht", InsertionRules.fieldText("Nachricht", "Nachricht", showingHint = false, 9, 9))
        assertEquals("Nachricht", InsertionRules.fieldText("Nachricht", "Nachricht", showingHint = false, 0, 0))
    }

    @Test fun `plain fields are filled without the clipboard, formatted ones are pasted`() {
        assertTrue(InsertionRules.canFillDirectly(true, showingHint = false, current = ""))
        assertTrue(InsertionRules.canFillDirectly(true, showingHint = true, current = "Message"))
        assertTrue(InsertionRules.canFillDirectly(true, showingHint = false, current = "Hi there", hasFormatting = false))
        assertFalse(InsertionRules.canFillDirectly(true, showingHint = false, current = "Hi @anna", hasFormatting = true))
        assertFalse(InsertionRules.canFillDirectly(false, showingHint = false, current = ""))
        // A rewrite could lose what the node does not show: paste instead.
        assertFalse(InsertionRules.canFillDirectly(true, showingHint = false, current = "Hi there", caretKnown = false))
        assertFalse(InsertionRules.canFillDirectly(true, showingHint = false, current = "Hi there", inWebContent = true))
        // An empty web field is still safe to fill.
        assertTrue(InsertionRules.canFillDirectly(true, showingHint = false, current = "", inWebContent = true))
    }

    @Test fun `text goes in at the caret and the caret ends after it`() {
        assertEquals("Hello world" to 11, InsertionRules.insertAtCaret("Hello ", 6, 6, "world"))
        assertEquals("Hi there, Bob" to 8, InsertionRules.insertAtCaret("Hi, Bob", 2, 2, " there"))
    }

    @Test fun `a selection is replaced, in either direction`() {
        assertEquals("Hi Ann" to 6, InsertionRules.insertAtCaret("Hi Bob", 3, 6, "Ann"))
        assertEquals("Hi Ann" to 6, InsertionRules.insertAtCaret("Hi Bob", 6, 3, "Ann"))
    }

    @Test fun `an unknown caret appends`() {
        assertEquals("abcX" to 4, InsertionRules.insertAtCaret("abc", -1, -1, "X"))
        assertEquals("abcX" to 4, InsertionRules.insertAtCaret("abc", 99, 99, "X"))
    }

    @Test fun `delete that removes the inserted text only where it was inserted`() {
        val field = "I typed this. Dictated text"
        assertEquals(14 until 27, InsertionRules.deletionRange(field, "Dictated text", caret = 27))
        // The user moved the caret away: removing could hit the wrong copy.
        assertNull(InsertionRules.deletionRange(field, "Dictated text", caret = 5))
        // Caret unknown: the last occurrence.
        assertEquals(14 until 27, InsertionRules.deletionRange(field, "Dictated text", caret = -1))
        assertNull(InsertionRules.deletionRange(field, "gone", caret = -1))
        assertNull(InsertionRules.deletionRange(field, "", caret = -1))
    }

    // --- spacing at the caret ---------------------------------------------

    private fun spaced(
        field: String,
        caret: Int,
        text: String,
    ) = InsertionRules.spacedForCaret(field, caret, caret, text)

    @Test fun `dictation after a word or punctuation gets a space in front`() {
        assertEquals(" see you", spaced("Thanks,", 7, "see you"))
        assertEquals(" and then", spaced("We met", 6, "and then"))
        assertEquals(" Next.", spaced("Done.", 5, "Next."))
    }

    @Test fun `nothing is added where the space is already there or not wanted`() {
        assertEquals("see you", spaced("Thanks, ", 8, "see you"))
        assertEquals("see you", spaced("", 0, "see you"))
        assertEquals("hello", spaced("(", 1, "hello"))
        // Dictation that starts with punctuation attaches to the word before.
        assertEquals(", right?", spaced("That works", 10, ", right?"))
        // A voice command's line break needs no space either.
        assertEquals("\n", spaced("Line one", 8, "\n"))
        // A straight quote could open or close; leave it as it is.
        assertEquals("quoted", spaced("He said \"", 9, "quoted"))
    }

    @Test fun `dictation that lands right before a word gets a space after it`() {
        // Caret in "Dear Ann thanks" between "Dear Ann " and "thanks".
        assertEquals("see you ", spaced("Dear Ann thanks", 9, "see you"))
        // Between two words with no gap at all: both sides.
        assertEquals(" big ", spaced("abc", 1, "big"))
    }

    @Test fun `scripts written without spaces get none`() {
        assertEquals("世界", spaced("你好", 2, "世界"))
        assertEquals("です", spaced("日本語", 3, "です"))
        assertEquals("ครับ", spaced("สวัสดี", 6, "ครับ"))
    }

    @Test fun `a selection is replaced with the spacing of its edges`() {
        // "old" selected in "say old now": spaces already around it.
        assertEquals("new", InsertionRules.spacedForCaret("say old now", 4, 7, "new"))
    }
}

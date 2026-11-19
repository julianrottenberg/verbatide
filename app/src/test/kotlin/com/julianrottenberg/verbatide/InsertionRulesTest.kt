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
}

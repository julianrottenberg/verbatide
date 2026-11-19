package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandsTest {
    @Test
    fun parsesDeleteCommands() {
        assertEquals(VoiceCommands.Command.DeleteLast, VoiceCommands.parse("delete that"))
        assertEquals(VoiceCommands.Command.DeleteLast, VoiceCommands.parse("Delete that."))
        assertEquals(VoiceCommands.Command.DeleteLast, VoiceCommands.parse("  SCRATCH THAT  "))
        assertEquals(VoiceCommands.Command.DeleteLast, VoiceCommands.parse("undo that!"))
        assertEquals(VoiceCommands.Command.DeleteLast, VoiceCommands.parse("undo this"))
        // Ordinary replies are dictation, not commands.
        assertEquals(null, VoiceCommands.parse("Delete it."))
        assertEquals(null, VoiceCommands.parse("Remove that."))
        assertEquals(VoiceCommands.Command.DeleteLast, VoiceCommands.parse("Delete last sentence"))
    }

    @Test
    fun parsesBreakCommands() {
        assertEquals(VoiceCommands.Command.Break("\n\n"), VoiceCommands.parse("new paragraph"))
        assertEquals(VoiceCommands.Command.Break("\n\n"), VoiceCommands.parse("Paragraph break."))
        assertEquals(VoiceCommands.Command.Break("\n"), VoiceCommands.parse("new line"))
        assertEquals(VoiceCommands.Command.Break("\n"), VoiceCommands.parse("Next line."))
    }

    @Test
    fun leavesNormalSpeechAlone() {
        assertNull(VoiceCommands.parse("please delete that file tomorrow"))
        assertNull(VoiceCommands.parse("the period of the loan is five years"))
        assertNull(VoiceCommands.parse("hello world"))
        assertNull(VoiceCommands.parse(""))
        assertNull(VoiceCommands.parse("   "))
        assertNull(VoiceCommands.parse("new paragraph please"))
    }

    @Test
    fun normalizeStripsPunctuationAndCase() {
        assertEquals("delete that", VoiceCommands.normalize("Delete that!!"))
        assertEquals("new line", VoiceCommands.normalize("  New   Line…  "))
        assertEquals("", VoiceCommands.normalize("?!"))
    }

    @Test
    fun applyInlineReplacesPunctuatedBreakPhrases() {
        assertEquals("done.\n\nmoving on", VoiceCommands.applyInline("done. new paragraph. moving on"))
        assertEquals("first.\nsecond", VoiceCommands.applyInline("first. new line. second"))
        assertEquals("first.\nsecond", VoiceCommands.applyInline("first. NEW LINE. second"))
    }

    @Test
    fun applyInlineLeavesUnpunctuatedPhrasesAlone() {
        // "new line" is common in normal prose, so without punctuation it is not a command.
        assertEquals("first new line second", VoiceCommands.applyInline("first new line second"))
        assertEquals("we'll add a new line item", VoiceCommands.applyInline("we'll add a new line item"))
        assertEquals("the new lineup shipped", VoiceCommands.applyInline("the new lineup shipped"))
    }

    @Test
    fun applyInlineCollapsesRunawayBreaks() {
        assertEquals("a.\n\nb", VoiceCommands.applyInline("a.\n\n\nb"))
    }

    @Test
    fun inlineIfEnabledRespectsToggle() {
        val text = "done. new paragraph. moving on"
        assertEquals("done.\n\nmoving on", VoiceCommands.inlineIfEnabled(true, text))
        assertEquals(text, VoiceCommands.inlineIfEnabled(false, text))
    }

    @Test fun `german whole-utterance commands`() {
        assertEquals(VoiceCommands.Command.DeleteLast, VoiceCommands.parse("Lösch das."))
        assertEquals(VoiceCommands.Command.Break("\n\n"), VoiceCommands.parse("Neuer Absatz"))
        assertEquals(VoiceCommands.Command.Break("\n"), VoiceCommands.parse("neue Zeile!"))
    }

    @Test fun `german inline breaks only between punctuation`() {
        assertEquals("Erster Punkt.\n\nZweiter Punkt.", VoiceCommands.applyInline("Erster Punkt. Neuer Absatz. Zweiter Punkt."))
        // Inside prose it stays prose.
        assertEquals("Wir brauchen eine neue Zeile im Formular.", VoiceCommands.applyInline("Wir brauchen eine neue Zeile im Formular."))
    }

    @Test fun `a sentence that starts with a break phrase stays prose`() {
        assertEquals("Next line is the important one.", VoiceCommands.applyInline("Next line is the important one."))
        assertEquals("New paragraph ideas are welcome.", VoiceCommands.applyInline("New paragraph ideas are welcome."))
        assertEquals("Neue Zeile wird gebraucht.", VoiceCommands.applyInline("Neue Zeile wird gebraucht."))
    }

    @Test fun `a break phrase at the very end still breaks`() {
        assertEquals("Done.\n", VoiceCommands.applyInline("Done. New line"))
    }
}

package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptProcessorTest {
    private val processor = TranscriptProcessor { it.replace("verbatide", "Verbatide") }
    private val chat = listOf(Provider.MISTRAL)

    private fun prepare(
        raw: String?,
        commands: Boolean = true,
        cleanup: Boolean = false,
        usable: List<Provider> = chat,
    ) = processor.prepare(raw, commands, cleanup) { usable }

    private fun dictation(p: TranscriptProcessor.Prepared) = p as TranscriptProcessor.Prepared.Dictation

    @Test fun `blank transcript is silence`() {
        assertEquals(TranscriptProcessor.Prepared.Silent, prepare(null))
        assertEquals(TranscriptProcessor.Prepared.Silent, prepare("  \n"))
    }

    @Test fun `dictionary replacements apply`() {
        assertEquals("open Verbatide now", dictation(prepare("open verbatide now")).text)
    }

    @Test fun `cleanup off does not even look for providers`() {
        var asked = false
        val p = processor.prepare("hello there", true, false) { asked = true; chat }
        assertEquals(TranscriptProcessor.CleanupPlan.Off, dictation(p).cleanup)
        assertFalse(asked)
    }

    @Test fun `cleanup runs with the usable providers`() {
        val plan = dictation(prepare("hello there", cleanup = true)).cleanup
        assertEquals(TranscriptProcessor.CleanupPlan.Run(chat), plan)
    }

    @Test fun `cleanup is skipped when the text is too long`() {
        val long = "word ".repeat(PostProcessor.MAX_INPUT_CHARS / 4)
        val plan = dictation(prepare(long, cleanup = true)).cleanup as TranscriptProcessor.CleanupPlan.Skip
        assertEquals("too long to clean up", plan.failure)
        assertEquals("Too long to clean up. Inserted as spoken.", plan.message)
    }

    @Test fun `cleanup is skipped when no provider has a key`() {
        val plan = dictation(prepare("hello there", cleanup = true, usable = emptyList())).cleanup as TranscriptProcessor.CleanupPlan.Skip
        assertEquals("cleanup key missing", plan.failure)
        assertEquals("Cleanup has no API key. Inserted as spoken.", plan.message)
    }

    @Test fun `inline new paragraph becomes a break inside the text`() {
        val text = dictation(prepare("First point. New paragraph. Second point.")).text
        assertTrue(text, text.contains("\n\n"))
        assertFalse(text.contains("aragraph"))
    }

    @Test fun `a bare break command is returned as a command, not text`() {
        assertEquals(TranscriptProcessor.Prepared.Break("\n\n"), prepare("New paragraph."))
        assertEquals(TranscriptProcessor.Prepared.Break("\n"), prepare("new line"))
    }

    @Test fun `delete that is a command`() {
        assertEquals(TranscriptProcessor.Prepared.DeleteLast, prepare("Scratch that."))
    }

    @Test fun `with commands off the words stay`() {
        val p = dictation(prepare("new paragraph", commands = false))
        assertEquals("new paragraph", p.text)
        assertEquals("a. new paragraph. b", dictation(prepare("a. new paragraph. b", commands = false)).text)
    }

    // --- guard ----------------------------------------------------------

    private val transcript = "the quick brown fox jumps over the lazy dog today now"
    private val changed = "the slow green cat jumps over the lazy dog today now"

    @Test fun `cleanup within the allowance is accepted`() {
        val s = processor.accept(transcript, "The quick brown fox jumps over the lazy dog today, now.", CleanupLevel.LIGHT, false, true)
        assertTrue(s.cleaned)
        assertEquals("The quick brown fox jumps over the lazy dog today, now.", s.text)
        assertEquals(null, s.failure)
        assertEquals(null, s.message)
    }

    @Test fun `a rejected cleanup returns the raw text with a note`() {
        val s = processor.accept(transcript, changed, CleanupLevel.LIGHT, false, true)
        assertFalse(s.cleaned)
        assertEquals(transcript, s.text)
        assertNotNull(s.failure)
        assertTrue(s.failure!!.startsWith("cleanup changed "))
        assertEquals("Kept your words: cleanup changed too much", s.message)
    }

    @Test fun `a tone raises the allowance`() {
        assertFalse(processor.accept(transcript, changed, CleanupLevel.LIGHT, hasTone = false, guardOn = true).cleaned)
        assertTrue(processor.accept(transcript, changed, CleanupLevel.LIGHT, hasTone = true, guardOn = true).cleaned)
    }

    @Test fun `guard off keeps the cleaned text`() {
        assertTrue(processor.accept(transcript, changed, CleanupLevel.LIGHT, false, guardOn = false).cleaned)
    }

    @Test fun `a filler-only transcript accepts only an empty answer`() {
        assertTrue(processor.accept("um uh", "Um.", CleanupLevel.LIGHT, false, true).cleaned)
        val invented = processor.accept("um uh", "Sure, here is the answer you wanted.", CleanupLevel.LIGHT, false, true)
        assertFalse(invented.cleaned)
        assertEquals("um uh", invented.text)
    }

    @Test fun `a failed cleanup keeps the transcript and records only a summary`() {
        val s = processor.failed("hello there", "HTTP 503: hello there was echoed")
        assertEquals("hello there", s.text)
        assertEquals("cleanup failed: ${SafeError.summary("HTTP 503")}", s.failure)
        assertFalse(s.failure!!.contains("echoed"))
        assertTrue(s.message!!.startsWith("Cleanup failed ("))
        assertEquals("Cleanup failed. Inserted as spoken.", processor.failed("x", null).message)
    }

    // --- redo parity ----------------------------------------------------

    @Test fun `redo transcribe yields the same text as live for the same input`() {
        listOf(
            "open verbatide now",
            "First point. New paragraph. Second point.",
            "plain sentence with nothing special",
            "a. new line. b",
        ).forEach { raw ->
            assertEquals(raw, dictation(prepare(raw)).text, processor.redoText(raw, true))
            assertEquals(raw, dictation(prepare(raw, commands = false)).text, processor.redoText(raw, false))
        }
    }

    @Test fun `language hint prefers the pinned language`() {
        assertEquals("German", TranscriptProcessor.languageHint("de", "en"))
        assertEquals("fr", TranscriptProcessor.languageHint("auto", "fr"))
        assertEquals(null, TranscriptProcessor.languageHint("auto", null))
    }

    @Test fun `toEntry keeps the raw text and the cleanup details`() {
        val stt = HistoryEntry(ts = 1, text = "raw", provider = "mistral")
        val s = processor.accept("raw words here", "Raw words here.", CleanupLevel.LIGHT, false, true)
        val e = s.toEntry(stt, "groq", "m", PostProcessor.Reasoning.DEFAULT, 42)
        assertEquals("raw", e.rawText)
        assertTrue(e.cleaned)
        assertEquals("groq", e.cleanupProvider)
        assertEquals(42L, e.cleanupMs)
        assertEquals("", e.reasoning)
    }
}

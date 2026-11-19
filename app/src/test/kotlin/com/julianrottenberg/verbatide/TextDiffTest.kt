package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDiffTest {
    @Test
    fun identicalTextIsUnchanged() {
        val text = "Hello, Verbatide!"
        assertEquals(listOf(TextDiffPart(text, TextDiffKind.UNCHANGED)), TextDiff.wordDiff(text, text))
    }

    @Test
    fun replacementMarksOldAndNewWords() {
        val diff = TextDiff.wordDiff("meet me tomorrow", "meet me today")

        assertEquals(TextDiffKind.REMOVED, diff.first { "tomorrow" in it.text }.kind)
        assertEquals(TextDiffKind.ADDED, diff.first { "today" in it.text }.kind)
        assertEquals("meet me ", diff.first().text)
        assertEquals(TextDiffKind.UNCHANGED, diff.first().kind)
    }

    @Test
    fun insertionAndDeletionPreserveBothSourceTexts() {
        val before = "one two three"
        val after = "one new three"
        val diff = TextDiff.wordDiff(before, after)

        assertEquals(before, diff.filter { it.kind != TextDiffKind.ADDED }.joinToString("") { it.text })
        assertEquals(after, diff.filter { it.kind != TextDiffKind.REMOVED }.joinToString("") { it.text })
    }

    @Test
    fun punctuationChangesAreVisible() {
        val diff = TextDiff.wordDiff("Hello world.", "Hello world!")

        assertTrue(diff.any { it.kind == TextDiffKind.REMOVED && "." in it.text })
        assertTrue(diff.any { it.kind == TextDiffKind.ADDED && "!" in it.text })
    }

    @Test
    fun caseAndWhitespaceChangesDoNotCreateNoise() {
        assertEquals(
            listOf(TextDiffPart("Hello\nworld", TextDiffKind.UNCHANGED)),
            TextDiff.wordDiff("hello world", "Hello\nworld"),
        )
    }

    @Test
    fun unicodeWordsAndApostrophesStayTogether() {
        val diff = TextDiff.wordDiff("Jürgen ist's alt", "Jürgen ist neu")

        assertTrue(diff.none { it.kind != TextDiffKind.UNCHANGED && "Jürgen" in it.text })
        assertTrue(diff.any { it.kind == TextDiffKind.REMOVED && "ist's" in it.text })
        assertEquals("Jürgen ", diff.first().text)
    }

    @Test
    fun emptyInputsAreHandled() {
        assertTrue(TextDiff.wordDiff("", "").isEmpty())
        assertEquals(listOf(TextDiffPart("new text", TextDiffKind.ADDED)), TextDiff.wordDiff("", "new text"))
        assertEquals(listOf(TextDiffPart("old text", TextDiffKind.REMOVED)), TextDiff.wordDiff("old text", ""))
    }

    @Test fun `runs merge neighbours and keep the text in order`() {
        val parts = TextDiff.wordDiff("um i think their late", "I think they're late.")
        val runs = TextDiff.runs(parts)
        assertTrue(runs.any { it.kind == TextDiffKind.REMOVED && it.text.contains("um") })
        assertTrue(runs.any { it.kind == TextDiffKind.ADDED && it.text.contains("they're") })
        // Every run is non-empty and same-kind neighbours are merged.
        assertTrue(runs.all { it.text.isNotEmpty() })
        assertTrue(runs.zipWithNext().none { (a, b) -> a.kind == b.kind })
    }

    @Test fun `runs of identical text are unchanged only`() {
        val runs = TextDiff.runs(TextDiff.wordDiff("same", "same"))
        assertEquals(listOf(TextDiffPart("same", TextDiffKind.UNCHANGED)), runs)
    }
}

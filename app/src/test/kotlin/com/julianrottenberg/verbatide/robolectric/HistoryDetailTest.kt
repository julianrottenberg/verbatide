package com.julianrottenberg.verbatide.robolectric

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.ui.screens.HistoryDetail
import com.julianrottenberg.verbatide.ui.screens.HistoryOperation
import com.julianrottenberg.verbatide.ui.screens.HistoryUiState
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The detail sheet of one history entry: what it shows about the dictation,
 * which actions it offers for which kind of entry, and that nothing can be
 * started while another operation is running.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class HistoryDetailTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private val base = HistoryEntry(ts = 1_700_000_000_000, text = "Hello world.", provider = "groq")

    private fun show(
        entry: HistoryEntry,
        state: HistoryUiState = HistoryUiState(isLoading = false),
    ) {
        compose.setContent {
            VerbatideTheme {
                HistoryDetail(
                    entry = entry,
                    state = state,
                    snackbarHostState = SnackbarHostState(),
                    onCopy = { calls += "copy" },
                    onShare = { calls += "share" },
                    onPlay = { calls += "play" },
                    onRetranscribe = { calls += "retranscribe" },
                    onCleanup = { calls += "cleanup" },
                    onDeleted = { calls += "deleted" },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun exists(text: String) = compose.onNodeWithText(text).assertExists()

    private fun absent(text: String) = compose.onAllNodesWithText(text).assertCountEquals(0)

    private fun press(text: String) {
        compose.onNodeWithText(text).performScrollTo().performClick()
        compose.waitForIdle()
    }

    // ---- what it says about the entry -----------------------------------------------------------

    @Test fun `the details name the provider, model, language, timing and stored audio of the dictation`() {
        show(
            base.copy(
                provider = "groq", model = "whisper-large-v3", lang = "de", fallbackDepth = 2, sttMs = 1250,
                cleaned = true, cleanupProvider = "openai", cleanupModel = "gpt-test", reasoning = "low", cleanupMs = 800,
                rawText = "hello world um", recording = "rec-1", durMs = 4000, failure = "HTTP 503 (provider error)",
            ),
        )

        exists("Hello world.")
        exists("Groq")
        exists("whisper-large-v3")
        exists("de")
        exists("#3")
        exists("1250 ms")
        exists("OpenAI")
        exists("gpt-test")
        exists("low")
        exists("800 ms")
        exists("Yes (4s)")
        exists("HTTP 503 (provider error)")
        exists("On")
        absent("Primary")
    }

    @Test fun `an entry with nothing recorded shows dashes instead of blanks, and says audio was not kept`() {
        show(base.copy(provider = ""))

        compose.onAllNodesWithText("—").assertCountEquals(9)
        exists("Primary")
        exists("Off")
        exists("No")
    }

    @Test fun `on-device entries are labelled for people, not by their stored id`() {
        show(base.copy(provider = "on-device"))

        exists("On this phone")
        absent("on-device")
    }

    // ---- the cleanup diff -----------------------------------------------------------------------

    private fun spokenDiffs(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher("spoken diff") { node -> spoken(node) != null })
            .fetchSemanticsNodes()
            .mapNotNull { spoken(it) }

    private fun spoken(node: androidx.compose.ui.semantics.SemanticsNode): String? =
        node.config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull { it.contains("Removed:") || it.contains("Added:") }

    @Test fun `a cleaned entry shows what cleanup changed, read out as removed and added words`() {
        show(base.copy(text = "Hello world.", rawText = "hello um world", cleaned = true))
        // The diff is computed off the main thread; wait for it to replace the spinner.
        compose.waitUntil(5_000) { spokenDiffs().isNotEmpty() }

        exists("What cleanup changed")
        exists("Removed words are struck through; added words are highlighted.")
        val spoken = spokenDiffs().single()
        assertTrue(spoken, spoken.contains("Removed: um."))
    }

    @Test fun `an entry that was not cleaned, or was cleaned to the same text, has no diff section`() {
        show(base.copy(text = "same", rawText = "same", cleaned = true))

        absent("What cleanup changed")
    }

    @Test fun `an entry without raw text has no diff section`() {
        show(base)

        absent("What cleanup changed")
    }

    // ---- actions --------------------------------------------------------------------------------

    @Test fun `copy and share are always offered and report back`() {
        show(base)

        press("Copy")
        press("Share")

        assertEquals(listOf("copy", "share"), calls)
    }

    @Test fun `an entry without audio offers cleanup but neither playback nor re-transcribing`() {
        show(base)

        absent("Play audio")
        absent("Re-transcribe kept audio")
        exists("Re-run cleanup")
        press("Re-run cleanup")
        assertEquals(listOf("cleanup"), calls)
    }

    @Test fun `an entry with audio can be played and re-transcribed`() {
        show(base.copy(recording = "rec-1", durMs = 1000))

        press("Play audio")
        press("Re-transcribe kept audio")

        assertEquals(listOf("play", "retranscribe"), calls)
    }

    @Test fun `while its audio plays the button offers to stop it`() {
        show(base.copy(recording = "rec-1", durMs = 1000), HistoryUiState(isLoading = false, playingRecordingId = "rec-1"))

        exists("Stop audio")
        absent("Play audio")
    }

    @Test fun `audio playing for another entry does not change this entry's button`() {
        show(base.copy(recording = "rec-1", durMs = 1000), HistoryUiState(isLoading = false, playingRecordingId = "rec-2"))

        exists("Play audio")
    }

    @Test fun `an entry with no text at all has nothing to run cleanup on`() {
        show(base.copy(text = "", rawText = ""))

        absent("Re-run cleanup")
    }

    @Test fun `cleanup is offered from the raw text even when the final text is empty`() {
        show(base.copy(text = "", rawText = "raw words", cleaned = true))

        exists("Re-run cleanup")
    }

    // ---- while another operation runs -----------------------------------------------------------

    @Test fun `while an operation runs every action is disabled and the sheet says which one`() {
        show(
            base.copy(recording = "rec-1", durMs = 1000),
            HistoryUiState(isLoading = false, busyEntryTs = base.ts, busyOperation = HistoryOperation.CLEANUP),
        )

        exists("Running cleanup again…")
        listOf("Copy", "Share", "Play audio", "Re-transcribe kept audio", "Re-run cleanup", "Delete entry and recording").forEach {
            compose.onNodeWithText(it).assertIsNotEnabled()
        }
    }

    @Test fun `a re-transcription of this entry is announced as such`() {
        show(
            base.copy(recording = "rec-1", durMs = 1000),
            HistoryUiState(isLoading = false, busyEntryTs = base.ts, busyOperation = HistoryOperation.RETRANSCRIBE),
        )

        exists("Transcribing the kept recording again…")
    }

    @Test fun `an operation on a different entry still locks this sheet, with a neutral message`() {
        show(
            base,
            HistoryUiState(isLoading = false, busyEntryTs = base.ts + 1, busyOperation = HistoryOperation.CLEANUP),
        )

        exists("Another history operation is running…")
        compose.onNodeWithText("Copy").assertIsNotEnabled()
    }

    @Test fun `with nothing running the actions are enabled and no busy message is shown`() {
        show(base)

        compose.onNodeWithText("Copy").assertIsEnabled()
        absent("Running cleanup again…")
        absent("Another history operation is running…")
    }

    // ---- delete ---------------------------------------------------------------------------------

    @Test fun `deleting asks first, showing the start of the text, and does nothing when cancelled`() {
        show(base)

        press("Delete entry and recording")

        exists("Delete entry?")
        compose.onAllNodesWithText("Hello world.").assertCountEquals(2)
        assertTrue("nothing is deleted before confirming", calls.isEmpty())

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        absent("Delete entry?")
        assertTrue(calls.isEmpty())
    }

    @Test fun `confirming the delete reports it once`() {
        show(base)
        press("Delete entry and recording")

        compose.onNodeWithText("Delete entry").performClick()
        compose.waitForIdle()

        assertEquals(listOf("deleted"), calls)
    }

    @Test fun `the delete confirmation shortens a long text to 160 characters`() {
        val long = "word ".repeat(60).trim()
        show(base.copy(text = long))
        press("Delete entry and recording")

        val shortened = long.take(160) + "…"
        compose.onNodeWithText(shortened).assertExists()
    }
}

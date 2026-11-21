package com.julianrottenberg.verbatide.robolectric

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertCountEquals
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.Tone
import com.julianrottenberg.verbatide.ui.screens.ToneInstructionEditor
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The form that edits a tone's instruction. CreateToneDialog is not covered: an
 * AlertDialog holding a text field never settles under Robolectric (see the note
 * in UiFlowsTest), so its name and instruction checks cannot be driven here.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class ToneEditorTest {
    @get:Rule
    val compose = createComposeRule()

    // ---- ToneInstructionEditor ------------------------------------------------------------------

    private val custom = Tone(key = "custom_1", label = "Pirate", description = "", instruction = "Talk like a pirate.", isCustom = true)
    private val builtIn = Tone(key = "formal", label = "Formal", description = "", instruction = "Use a formal register.")

    private val saves = mutableListOf<String>()
    private var resets = 0
    private val savingStates = mutableListOf<Boolean>()

    private fun showEditor(
        tone: Tone,
        builtInTone: Tone?,
        startSaving: Boolean = false,
    ) {
        compose.setContent {
            VerbatideTheme {
                var saving by androidx.compose.runtime.remember { mutableStateOf(startSaving) }
                ToneInstructionEditor(
                    tone = tone,
                    builtIn = builtInTone,
                    saving = saving,
                    onSaving = {
                        saving = it
                        savingStates += it
                    },
                    onSave = { saves += it },
                    onReset = { resets++ },
                )
            }
        }
        compose.waitForIdle()
    }

    @Test fun `the editor starts with the tone's instruction and saves what was typed`() {
        showEditor(custom, builtInTone = null)

        compose.onAllNodes(hasSetTextAction())[0].assertTextContains("Talk like a pirate.")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Talk like a ship's cook.")
        compose.onNodeWithText("Save instruction").performClick()
        compose.waitForIdle()

        assertEquals(listOf("Talk like a ship's cook."), saves)
        assertEquals("the screen is locked while saving, then released", listOf(true, false), savingStates)
    }

    @Test fun `save is disabled while a save is already running`() {
        showEditor(custom, builtInTone = builtIn, startSaving = true)

        compose.onNodeWithText("Save instruction").assertIsNotEnabled()
        compose.onNodeWithText("Reset to built-in instruction").assertIsNotEnabled()
    }

    @Test fun `a custom tone has no reset to a built-in instruction`() {
        showEditor(custom, builtInTone = null)

        compose.onAllNodesWithText("Reset to built-in instruction").assertCountEquals(0)
    }

    @Test fun `an unchanged built-in tone offers no reset either`() {
        showEditor(builtIn, builtInTone = builtIn)

        compose.onAllNodesWithText("Reset to built-in instruction").assertCountEquals(0)
    }

    @Test fun `an edited built-in tone can be reset, which restores the text in the field`() {
        val edited = builtIn.copy(instruction = "Use a stiff, formal register with long words.")
        showEditor(edited, builtInTone = builtIn)
        compose.onAllNodes(hasSetTextAction())[0].assertTextContains(edited.instruction)

        compose.onNodeWithText("Reset to built-in instruction").performClick()
        compose.waitForIdle()

        assertEquals(1, resets)
        compose.onAllNodes(hasSetTextAction())[0].assertTextContains(builtIn.instruction)
        assertEquals(listOf(true, false), savingStates)
        assertTrue("reset saves nothing by itself", saves.isEmpty())
    }
}

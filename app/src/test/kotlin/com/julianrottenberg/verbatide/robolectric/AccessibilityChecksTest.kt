package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.VerbatideApp
import com.julianrottenberg.verbatide.ui.screens.AboutScreen
import com.julianrottenberg.verbatide.ui.screens.CleanupScreen
import com.julianrottenberg.verbatide.ui.screens.DiagnosticsScreen
import com.julianrottenberg.verbatide.ui.screens.DictionaryScreen
import com.julianrottenberg.verbatide.ui.screens.HistoryScreen
import com.julianrottenberg.verbatide.ui.screens.PersonalizeScreen
import com.julianrottenberg.verbatide.ui.screens.PrivacyScreen
import com.julianrottenberg.verbatide.ui.screens.SettingsScreen
import com.julianrottenberg.verbatide.ui.screens.TonesScreen
import com.julianrottenberg.verbatide.ui.screens.TranscriptionScreen
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Automated accessibility checks on every screen: each control TalkBack can
 * activate has something to announce, and a touch target of at least 48 dp
 * in both directions. Runs in CI with the other Robolectric tests.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class AccessibilityChecksTest {
    @get:Rule
    val compose = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun check(
        name: String,
        content: @Composable (AppNav) -> Unit,
    ) {
        compose.setContent {
            VerbatideTheme {
                val controller = rememberNavController()
                val nav = remember(controller) { AppNav(controller) }
                content(nav)
            }
        }
        compose.waitForIdle()
        Thread.sleep(400)
        compose.waitForIdle()
        val density = ctx.resources.displayMetrics.density
        val problems = ArrayList<String>()
        var checked = 0
        fun visit(node: SemanticsNode) {
            val c = node.config
            // A control scrolled fully out of view is clipped to nothing; it is
            // measured when a run shows it (the same screen at normal text).
            val offScreen = node.boundsInRoot.width <= 0f || node.boundsInRoot.height <= 0f
            if (!offScreen && c.contains(SemanticsActions.OnClick) && c.getOrNull(SemanticsProperties.Disabled) == null) {
                checked++
                val label =
                    listOfNotNull(
                        c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
                        c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text },
                        c.getOrNull(SemanticsProperties.EditableText)?.text,
                        c.getOrNull(SemanticsProperties.StateDescription),
                        c.getOrNull(SemanticsActions.OnClick)?.label,
                    ).joinToString(" ").trim()
                val w = node.touchBoundsInRoot.width / density
                val h = node.touchBoundsInRoot.height / density
                if (label.isEmpty()) problems += "unlabelled control at ${node.boundsInRoot}"
                if (w < 47.5f || h < 47.5f) problems += "\"$label\" touch target ${w.toInt()}x${h.toInt()} dp"
            }
            node.children.forEach { visit(it) }
        }
        visit(compose.onRoot().fetchSemanticsNode())
        assertTrue("$name: no controls found, so nothing was checked", checked > 0)
        assertTrue("$name:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    private fun seedHistory() {
        HistoryManager.append(
            ctx,
            HistoryEntry(ts = System.currentTimeMillis() - 60_000, text = "Remind me to call the dentist.", provider = "on-device", model = "Parakeet 110M"),
        )
    }

    @Test fun home() = check("Home") { VerbatideApp() }

    // The same checks at 200 % font scale, the largest Android offers: every
    // control must still have a label and a 48 dp target when text doubles.
    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun homeAtLargestText() = check("Home at 200 %") { VerbatideApp() }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun settingsAtLargestText() = check("Settings at 200 %") { SettingsScreen(it) }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun transcriptionAtLargestText() = check("Transcription at 200 %") { TranscriptionScreen(it) }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun cleanupAtLargestText() = check("Cleanup at 200 %") { CleanupScreen(it) }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun privacyAtLargestText() = check("Privacy at 200 %") { PrivacyScreen(it) }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun historyAtLargestText() {
        seedHistory()
        check("History at 200 %") { HistoryScreen(it) }
    }

    @Test fun settings() = check("Settings") { SettingsScreen(it) }

    @Test fun transcription() = check("Transcription") { TranscriptionScreen(it) }

    @Test fun cleanup() = check("Cleanup") { CleanupScreen(it) }

    @Test fun personalize() = check("Personalize") { PersonalizeScreen(it) }

    @Test fun dictionary() = check("Dictionary") { DictionaryScreen(it) }

    @Test fun tones() = check("Tones") { TonesScreen(it) }

    @Test fun privacy() = check("Privacy") { PrivacyScreen(it) }

    @Test fun diagnostics() = check("Diagnostics") { DiagnosticsScreen(it) }

    @Test fun about() = check("About") { AboutScreen(it) }

    @Test fun history() {
        seedHistory()
        check("History") { HistoryScreen(it) }
    }

    @Test fun `the check catches an unlabelled control`() {
        val failure =
            runCatching {
                check("Bad") {
                    Box(Modifier.size(20.dp).clickable {})
                }
            }.exceptionOrNull()
        assertTrue("the check must fail on a control with no label", failure is AssertionError)
        // Compose widens a small clickable's touch area to 48 dp by itself,
        // so only the missing label is reported here.
        assertTrue(failure!!.message.orEmpty(), failure.message.orEmpty().contains("unlabelled"))
    }
}

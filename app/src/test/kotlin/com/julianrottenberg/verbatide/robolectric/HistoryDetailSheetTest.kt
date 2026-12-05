package com.julianrottenberg.verbatide.robolectric

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.ui.screens.HistoryDetail
import com.julianrottenberg.verbatide.ui.screens.HistoryDetailSheet
import com.julianrottenberg.verbatide.ui.screens.HistoryUiState
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Where the History detail sheet sits. Material3 pads a sheet's content for the
 * status bar by as much as the sheet overlaps it at that moment, so a sheet
 * whose top reaches into the status bar changes its own height as it moves
 * (issuetracker.google.com/issues/285847707). It must stay below the status
 * bar. The insets go to the sheet's own window only, so the sheet must read
 * them from there.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class HistoryDetailSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private fun open(entry: HistoryEntry) {
        compose.setContent {
            VerbatideTheme {
                HistoryDetailSheet(onDismiss = {}) {
                    HistoryDetail(
                        entry = entry,
                        state = HistoryUiState(isLoading = false),
                        snackbarHostState = SnackbarHostState(),
                        onCopy = {},
                        onShare = {},
                        onPlay = {},
                        onRetranscribe = {},
                        onCleanup = {},
                        onDeleted = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        applyInsets()
        compose.waitForIdle()
    }

    // A tall status bar, as on phones with a camera cutout (about 6 % of the
    // screen), and a gesture navigation bar, given to the sheet's window.
    private fun applyInsets() {
        val decor = ShadowDialog.getLatestDialog().window!!.decorView
        val insets =
            WindowInsetsCompat
                .Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, STATUS_BAR_PX, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, NAV_BAR_PX))
                .build()
        compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(decor, insets) }
    }

    // The sheet's pane; the drag handle's tooltip is a pane too, an announced one.
    private fun sheet() =
        compose
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle) and
                    SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion),
            ).fetchSemanticsNode()

    private fun sheetTop(): Float = sheet().boundsInWindow.top

    @Test fun `a long entry's sheet stays below the status bar`() {
        open(HistoryEntry(ts = 1_700_000_000_000, text = "Hallo Anna, bin gleich da. ".repeat(60), provider = "groq"))

        assertTrue("sheet top ${sheetTop()} is inside the status bar ($STATUS_BAR_PX px)", sheetTop() >= STATUS_BAR_PX)
    }

    @Test fun `a short entry's sheet stays below the status bar too`() {
        open(HistoryEntry(ts = 1_700_000_000_000, text = "Bin gleich da.", provider = "groq"))

        assertTrue("sheet top ${sheetTop()} is inside the status bar ($STATUS_BAR_PX px)", sheetTop() >= STATUS_BAR_PX)
    }

    @Test fun `the sheet keeps its height while it opens`() {
        // Content near the full height, as the detail once had: with Material3's
        // default content insets the sheet grows by what it overlaps of the
        // status bar on the way up.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            VerbatideTheme {
                HistoryDetailSheet(onDismiss = {}) { Spacer(Modifier.fillMaxWidth().fillMaxHeight(0.94f)) }
            }
        }
        applyInsets()
        val heights = sortedSetOf<Int>()
        repeat(60) {
            compose.mainClock.advanceTimeByFrame()
            runCatching { sheet().size.height }.getOrNull()?.takeIf { it > 0 }?.let(heights::add)
        }

        assertEquals("the sheet changed its height while opening: $heights", 1, heights.size)
    }

    private companion object {
        const val STATUS_BAR_PX = 160
        const val NAV_BAR_PX = 63
    }
}

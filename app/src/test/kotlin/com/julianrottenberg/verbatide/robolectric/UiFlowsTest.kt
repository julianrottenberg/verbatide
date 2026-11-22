package com.julianrottenberg.verbatide.robolectric

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.compose.runtime.Composable
import com.julianrottenberg.verbatide.QuotaChecker
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.Provider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import com.julianrottenberg.verbatide.ui.screens.ProviderSettingsState
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AdvancedSettings
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.CleanupLevel
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.VerbatideApp
import com.julianrottenberg.verbatide.ui.screens.CleanupScreen
import com.julianrottenberg.verbatide.ui.screens.ImportReviewDialog
import com.julianrottenberg.verbatide.ui.screens.PrivacyScreen
import com.julianrottenberg.verbatide.ui.screens.HistoryDetail
import com.julianrottenberg.verbatide.ui.screens.HistoryUiState
import com.julianrottenberg.verbatide.HistoryEntry
import androidx.compose.material3.SnackbarHostState
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import com.julianrottenberg.verbatide.BubbleLook
import com.julianrottenberg.verbatide.ui.screens.PersonalizeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Interaction tests for the flows where a mistake costs the user data or
 * privacy. They drive the real Compose screens on Robolectric and assert on
 * the stored settings, not on pixels. Opt-in: -Pverbatide.robolectric.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class UiFlowsTest {
    @get:Rule
    val compose = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(ctx)

    private fun show(content: @Composable (AppNav) -> Unit) {
        compose.setContent {
            VerbatideTheme {
                val controller = rememberNavController()
                val nav = remember(controller) { AppNav(controller) }
                content(nav)
            }
        }
        compose.waitForIdle()
    }

    private fun idleIo() {
        // Screens load on Dispatchers.IO; let that finish, then settle.
        Thread.sleep(400)
        compose.waitForIdle()
    }

    @Test fun `choosing a cleanup level stores it`() {
        prefs.edit().putBoolean("use_post_processing", true).commit()
        show { CleanupScreen(it) }
        compose.onNodeWithText("Exact").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(CleanupLevel.EXACT, CleanupLevel.current(prefs))
    }

    @Test fun `basic cleanup shows the levels and hides guard and reasoning until advanced is switched on`() {
        prefs.edit().putBoolean("use_post_processing", true).commit()
        show { CleanupScreen(it) }
        idleIo()
        compose.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("Light (recommended)"))
        compose.onNodeWithText("Light (recommended)").assertIsDisplayed()
        compose.onAllNodesWithText("Protect my wording").assertCountEquals(0)
        compose.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("Show advanced settings"))
        compose.onNodeWithText("Show advanced settings").assertIsDisplayed().assertIsOff()
        compose.onNodeWithText("Show advanced settings").performClick()
        idleIo()
        assertTrue(AdvancedSettings.shown(prefs))
        compose.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("Protect my wording"))
        compose.onNodeWithText("Protect my wording").assertIsDisplayed()
        compose.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("Show advanced settings"))
        compose.onNodeWithText("Show advanced settings").assertIsDisplayed().assertIsOn()
    }

    @Test fun `basic transcription shows no fallback order and a key button only on the chosen provider`() {
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, false).commit()
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        show { com.julianrottenberg.verbatide.ui.screens.TranscriptionScreen(it) }
        idleIo()
        compose.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText("Show advanced settings"))
        compose.onAllNodesWithText("If a transcription request fails", substring = true).assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Set Groq key", substring = true).assertCountEquals(1)
        compose.onAllNodesWithContentDescription("Set OpenAI key", substring = true).assertCountEquals(0)
    }

    @Test fun `light is preselected and marked as recommended`() {
        prefs.edit().putBoolean("use_post_processing", true).putBoolean(AdvancedSettings.KEY_SHOW, true).commit()
        show { CleanupScreen(it) }
        compose.onNodeWithText("Light (recommended)").performScrollTo().assertIsDisplayed()
        assertEquals(CleanupLevel.LIGHT, CleanupLevel.current(prefs))
    }

    @Test fun `turning off kept recordings asks first and cancel keeps them`() {
        prefs.edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, true).commit()
        // No Keystore here: recordings are kept unencrypted, which the user agreed to.
        com.julianrottenberg.verbatide.LocalData.allowPlain(ctx)
        RecordingStore.save(ctx, "test-1", ByteArray(44 + 3200))
        show { PrivacyScreen(it) }
        idleIo()
        compose.onNodeWithText("Keep recordings").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Stop keeping recordings?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertTrue("recordings must stay on until confirmed", prefs.getBoolean(RecordingStore.KEY_KEEP_AUDIO, false))
        assertEquals(1, RecordingStore.count(ctx))
    }

    private fun showDetail(entry: HistoryEntry) =
        show { HistoryDetail(entry, HistoryUiState(), SnackbarHostState(), {}, {}, {}, {}, {}, {}) }

    @Test fun `History says when audio kept only for a retry is deleted`() {
        val until = java.util.Date(System.currentTimeMillis() + 3600_000L)
        showDetail(HistoryEntry(ts = 1L, text = "", provider = "groq", failure = "HTTP 503", recording = "r", durMs = 3000, audioUntil = until.time))

        val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(until)
        compose.onNodeWithText("Yes (3s), kept for a retry until $time").performScrollTo().assertIsDisplayed()
    }

    @Test fun `History shows audio the user keeps without a deletion time`() {
        showDetail(HistoryEntry(ts = 1L, text = "words", provider = "groq", recording = "r", durMs = 3000))

        compose.onNodeWithText("Yes (3s)").performScrollTo().assertIsDisplayed()
    }

    @Test fun `an import that moves the Custom endpoint warns and removes the Custom key`() {
        prefs.edit().putString("custom_stt_base_url", "https://mine.example/v1/audio/transcriptions").commit()
        // Robolectric has no Android keystore, so storing a key needs the
        // user's plaintext consent, as on a phone whose keystore is broken.
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "sk-custom-secret-123456", com.julianrottenberg.verbatide.Provider.CUSTOM))
        val json = """{"backup_version":4,"values":{"custom_stt_base_url":"https://other.example/v1/audio/transcriptions"}}"""
        compose.setContent { VerbatideTheme { ImportReviewDialog(json = json, onMessage = {}, onDismiss = {}) } }
        idleIo()
        compose.onNodeWithText("Different server").assertIsDisplayed()
        compose.onNodeWithText("Apply", substring = true).performClick()
        idleIo()
        assertEquals("https://other.example/v1/audio/transcriptions", prefs.getString("custom_stt_base_url", null))
        assertEquals(
            "the key must not follow the endpoint to a new server",
            "",
            SecurePrefs.getSttApiKey(ctx, com.julianrottenberg.verbatide.Provider.CUSTOM),
        )
    }

    /** Home reloads its status on Dispatchers.IO; under a loaded test run that can take longer than [idleIo]. */
    private fun awaitGone(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    // Robolectric has no Android Keystore: this is a phone that can keep History only unencrypted.
    @Test fun `Home asks before History is kept unencrypted, and the answer is stored`() {
        show { VerbatideApp() }
        idleIo()
        compose.onNodeWithText("History can't be encrypted on this phone").assertIsDisplayed()

        compose.onNodeWithText("Save unencrypted").performClick()
        idleIo()

        assertTrue(com.julianrottenberg.verbatide.LocalData.plainAllowed(ctx))
        assertTrue(com.julianrottenberg.verbatide.HistoryManager.enabled(prefs))
        awaitGone("History can't be encrypted on this phone")
    }

    @Test fun `turning History off answers the question too`() {
        show { VerbatideApp() }
        idleIo()

        compose.onNodeWithText("Turn History off").performClick()
        idleIo()

        assertFalse(com.julianrottenberg.verbatide.HistoryManager.enabled(prefs))
        assertFalse(com.julianrottenberg.verbatide.LocalData.plainAllowed(ctx))
        awaitGone("History can't be encrypted on this phone")
    }

    @Test fun `the setup checklist asks for the microphone when it is missing`() {
        show { VerbatideApp() }
        idleIo()
        compose.onNodeWithText("Allow the microphone").assertIsDisplayed()
        compose.onNodeWithText("Allow").assertIsDisplayed()
    }

    @Test fun `the setup checklist marks the microphone done once granted`() {
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        show { VerbatideApp() }
        idleIo()
        compose.onNodeWithText("Allowed").assertIsDisplayed()
    }

    // The key dialog itself (an AlertDialog holding a text field) never
    // settles under Robolectric: layout re-measures it endlessly, a plain
    // field as much as a password one. So the UI test stops at the key
    // dialog, and the steps after it are tested on the state class and on
    // ProviderConfig.useCloudAfterKeyCheck.
    @Test fun `use a cloud service opens a picker of services without Custom`() {
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        show { VerbatideApp() }
        // Home reads its setup state on Dispatchers.IO; wait for it rather
        // than for a fixed time.
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Use a cloud service").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Use a cloud service").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Transcribe with a cloud service").assertIsDisplayed()
        compose.onNodeWithText("Groq").assertExists()
        compose.onNodeWithText("fal.ai").assertExists()
        compose.onAllNodesWithText("Custom").assertCountEquals(0)
        compose.onNodeWithText("Next").assertIsNotEnabled()
        compose.onNodeWithText("Groq").performClick()
        compose.onNodeWithText("Next").assertIsEnabled()
        compose.onNodeWithText("Get a Groq API key").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Transcribe with a cloud service").assertCountEquals(0)
    }

    @Test fun `a saved key is checked and the result reaches the guided setup`() {
        SecurePrefs.allowPlaintext(ctx)
        val results = mutableListOf<Pair<Provider, QuotaChecker.KeyCheck>>()
        val state =
            ProviderSettingsState(
                ProviderConfig.Purpose.STT,
                ctx,
                prefs,
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main),
                androidx.compose.runtime.mutableIntStateOf(0),
            ) { _, _, key -> if (key.startsWith("gsk_")) QuotaChecker.KeyCheck.WORKS else QuotaChecker.KeyCheck.REJECTED }
        state.onKeyChecked = { p, check -> results += p to check }
        state.saveKey(Provider.GROQ, "gsk_test_key_1234567890")
        // The save and the check run on Dispatchers.IO and report on the main
        // thread: pump the main looper until they have, instead of sleeping a
        // fixed time that a slow CI runner can overrun.
        val deadline = System.currentTimeMillis() + 15_000
        while (results.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertEquals(listOf(Provider.GROQ to QuotaChecker.KeyCheck.WORKS), results)
        assertEquals("gsk_test_key_1234567890", SecurePrefs.getSttApiKey(ctx, Provider.GROQ))
    }

    @Test fun `moving the Custom address removes the Custom key before the address changes`() {
        val old = "https://mine.example/v1/audio/transcriptions"
        val new = "https://other.example/v1/audio/transcriptions"
        prefs.edit().putString("custom_stt_base_url", old).commit()
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "sk-custom-secret-123456", com.julianrottenberg.verbatide.Provider.CUSTOM))
        // Whenever the address changes, the key must already be gone.
        val keyWhenUrlChanged = mutableListOf<String>()
        val listener =
            android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, k ->
                if (k == "custom_stt_base_url" && p.getString(k, null) == new) {
                    keyWhenUrlChanged += SecurePrefs.getSttApiKey(ctx, com.julianrottenberg.verbatide.Provider.CUSTOM)
                }
            }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        val messages = mutableListOf<String>()
        val state =
            ProviderSettingsState(
                ProviderConfig.Purpose.STT,
                ctx,
                prefs,
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main),
                androidx.compose.runtime.mutableIntStateOf(0),
            )
        state.onMessage = { messages += it }
        state.saveCustomUrl(new)
        val deadline = System.currentTimeMillis() + 15_000
        while (messages.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        assertEquals(listOf(ctx.getString(com.julianrottenberg.verbatide.R.string.providers_custom_key_removed)), messages)
        assertEquals(new, prefs.getString("custom_stt_base_url", null))
        assertEquals(listOf(""), keyWhenUrlChanged)
    }

    @Test fun `a paused provider can be tried again without waiting out the day`() {
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, false).putBoolean(AdvancedSettings.KEY_SHOW, true).commit()
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.MISTRAL, Provider.GROQ))
        com.julianrottenberg.verbatide.ProviderHealth.block(prefs, Provider.GROQ, ProviderConfig.Purpose.STT, "HTTP 402 (out of quota)")
        show { com.julianrottenberg.verbatide.ui.screens.TranscriptionScreen(it) }
        idleIo()
        // The chain sits below the fold of a lazy list: scroll it into composition.
        compose.onNode(androidx.compose.ui.test.hasScrollAction())
            .performScrollToNode(androidx.compose.ui.test.hasText("Try it again now"))
        compose.onNodeWithText("Try it again now").performClick()
        compose.waitForIdle()
        assertFalse(com.julianrottenberg.verbatide.ProviderHealth.isBlocked(prefs, Provider.GROQ, ProviderConfig.Purpose.STT))
        compose.onAllNodesWithText("Try it again now").assertCountEquals(0)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h1200dp-320dpi")
    fun `on a tablet Settings shows the chosen section beside the list`() {
        show { VerbatideApp(startRoute = com.julianrottenberg.verbatide.ui.Routes.SETTINGS) }
        idleIo()
        // Transcription is open beside the list, without a back arrow.
        compose.onNodeWithText("Engine").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Back").assertCountEquals(0)
        // A row picks the section instead of leaving the screen.
        compose.onNodeWithText("Cleanup", substring = false).performClick()
        idleIo()
        compose.onNodeWithText("Clean up transcripts").assertIsDisplayed()
        compose.onAllNodesWithText("Engine").assertCountEquals(0)
        compose.onNode(androidx.compose.ui.test.hasText("Cleanup") and androidx.compose.ui.test.isSelected()).assertExists()
    }

    @Test fun `the bubble sliders store size and transparency`() {
        show { PersonalizeScreen(it) }
        idleIo()
        compose.onNodeWithContentDescription("Size").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(80f) }
        compose.onNodeWithContentDescription("Transparency").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        compose.waitForIdle()
        assertEquals(80, BubbleLook.sizePct(prefs))
        assertEquals(40, BubbleLook.transparencyPct(prefs))
        compose.onNodeWithText("80 %").assertIsDisplayed()
    }

    @Test fun `an install that had the larger bubble shows its size on the slider`() {
        prefs.edit().putBoolean(BubbleLook.KEY_LEGACY_LARGE, true).commit()
        show { PersonalizeScreen(it) }
        idleIo()
        compose.onNodeWithText("135 %").performScrollTo().assertIsDisplayed()
    }
}

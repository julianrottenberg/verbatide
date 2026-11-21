package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.ProviderConfig.Purpose
import com.julianrottenberg.verbatide.QuotaChecker
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.ui.screens.ProviderDialog
import com.julianrottenberg.verbatide.ui.screens.ProviderSettingsDialogs
import com.julianrottenberg.verbatide.ui.screens.ProviderSettingsState
import com.julianrottenberg.verbatide.ui.screens.SettingsLogic
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Key handling in Settings › Transcription / Cleanup: saving, checking, removing
 * a key, the consent to unencrypted storage, and adding a provider to the
 * chain. The key-entry dialogs hold text fields, which never settle under
 * Robolectric (see UiFlowsTest); the confirmation and choice dialogs do.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class ProviderDialogsTest {
    @get:Rule
    val compose = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(ctx)

    private val scope = CoroutineScope(Dispatchers.Default)
    private val messages = CopyOnWriteArrayList<String>()
    private val checked = CopyOnWriteArrayList<Pair<Provider, String>>()
    private var checkResult = QuotaChecker.KeyCheck.WORKS

    // No test calls allowPlaintext unless it says so: under Robolectric there is no keystore,
    // which is exactly a phone whose keystore fails, so a key is stored only with consent.

    @After fun tearDown() = scope.cancel()

    private fun state(purpose: Purpose = Purpose.STT): ProviderSettingsState =
        ProviderSettingsState(purpose, ctx, prefs, scope, mutableIntStateOf(0)) { _, p, key ->
            checked += p to key
            checkResult
        }.also { it.onMessage = { m -> messages += m } }

    private fun waitFor(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for: $what (messages=$messages)" }
            Thread.sleep(20)
        }
    }

    private fun show(state: ProviderSettingsState) {
        compose.setContent { VerbatideTheme { ProviderSettingsDialogs(state) } }
        compose.waitForIdle()
    }

    private fun str(
        id: Int,
        vararg a: Any,
    ) = ctx.getString(id, *a)

    private fun sttKey(p: Provider) = SecurePrefs.getSttApiKey(ctx, p)

    // ---- the key list ---------------------------------------------------------------------------

    @Test fun `loading shows which providers have a key, masked, and never the key itself`() {
        SecurePrefs.allowPlaintext(ctx)
        val key = "gsk_example_key_123456"
        assertTrue(SecurePrefs.putSttApiKey(ctx, key, Provider.GROQ))
        val s = state()
        assertFalse(s.keysLoaded)

        runBlocking { s.loadKeys() }

        assertTrue(s.keysLoaded)
        assertTrue(s.hasKey(Provider.GROQ))
        assertFalse(s.hasKey(Provider.OPENAI))
        assertEquals(SettingsLogic.maskKey(key), s.keyInfo(Provider.GROQ)!!.masked)
        assertFalse(s.keyInfo(Provider.GROQ)!!.masked.contains("example"))
        assertEquals("", s.keyInfo(Provider.OPENAI)!!.masked)
        assertNull("a provider that cannot transcribe is not listed", state(Purpose.CHAT).also { runBlocking { it.loadKeys() } }.keyInfo(Provider.FAL))
    }

    @Test fun `the purpose word follows the screen`() {
        assertEquals("transcription", state(Purpose.STT).purposeWord)
        assertEquals("cleanup", state(Purpose.CHAT).purposeWord)
    }

    @Test fun `closing a dialog only closes the one that was showing`() {
        val s = state()
        s.dialog = ProviderDialog.RemoveKey(Provider.GROQ)

        s.closeIf(ProviderDialog.Key(Provider.GROQ))
        assertEquals(ProviderDialog.RemoveKey(Provider.GROQ), s.dialog)

        s.closeIf(ProviderDialog.RemoveKey(Provider.GROQ))
        assertNull(s.dialog)
    }

    // ---- saving a key ---------------------------------------------------------------------------

    @Test fun `a saved key is checked and the user hears whether it works`() {
        SecurePrefs.allowPlaintext(ctx)
        checkResult = QuotaChecker.KeyCheck.WORKS
        val s = state()

        s.saveKey(Provider.GROQ, "gsk_example_key_123456")
        waitFor("result message") { messages.size == 2 }

        assertEquals(listOf(str(com.julianrottenberg.verbatide.R.string.providers_msg_checking, "Groq"), str(com.julianrottenberg.verbatide.R.string.providers_msg_key_works, "Groq")), messages.toList())
        assertEquals(listOf(Provider.GROQ to "gsk_example_key_123456"), checked.toList())
        assertEquals("gsk_example_key_123456", sttKey(Provider.GROQ))
    }

    @Test fun `each check result has its own message`() {
        SecurePrefs.allowPlaintext(ctx)
        val expected =
            mapOf(
                QuotaChecker.KeyCheck.WORKS to com.julianrottenberg.verbatide.R.string.providers_msg_key_works,
                QuotaChecker.KeyCheck.REJECTED to com.julianrottenberg.verbatide.R.string.providers_msg_key_rejected,
                QuotaChecker.KeyCheck.NO_CREDIT to com.julianrottenberg.verbatide.R.string.providers_msg_key_no_credit,
                QuotaChecker.KeyCheck.UNREACHABLE to com.julianrottenberg.verbatide.R.string.providers_msg_key_unchecked,
                QuotaChecker.KeyCheck.NOT_CHECKABLE to com.julianrottenberg.verbatide.R.string.providers_msg_saved,
            )
        expected.forEach { (result, res) ->
            messages.clear()
            checkResult = result
            val reported = CopyOnWriteArrayList<QuotaChecker.KeyCheck>()
            val s = state()
            s.onKeyChecked = { _, c -> reported += c }

            s.saveKey(Provider.MISTRAL, "mistral-key-${result.name}-123")
            waitFor("message for $result") { messages.size == 2 && reported.isNotEmpty() }

            assertEquals(result.name, str(res, "Mistral"), messages.last())
            assertEquals(listOf(result), reported.toList())
        }
    }

    @Test fun `an empty key removes the stored one without checking anything`() {
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "gsk_example_key_123456", Provider.GROQ))
        val s = state()

        s.saveKey(Provider.GROQ, "")
        waitFor("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(com.julianrottenberg.verbatide.R.string.providers_msg_removed, "Groq")), messages.toList())
        assertEquals("", sttKey(Provider.GROQ))
        assertTrue("there is nothing to check for a removed key", checked.isEmpty())
    }

    @Test fun `a key goes to the purpose of the screen it was entered on`() {
        SecurePrefs.allowPlaintext(ctx)
        val s = state(Purpose.CHAT)

        s.saveKey(Provider.GROQ, "gsk_chat_key_1234567")
        waitFor("result") { messages.size == 2 }

        assertEquals("gsk_chat_key_1234567", SecurePrefs.getChatApiKey(ctx, Provider.GROQ))
        assertEquals("", sttKey(Provider.GROQ))
    }

    // ---- consent to unencrypted storage ---------------------------------------------------------

    @Test fun `when the keystore fails nothing is stored and the user is asked, without the key in the log line`() {
        val s = state()

        s.saveKey(Provider.GROQ, "gsk_secret_value_123456")
        waitFor("consent dialog") { s.dialog != null }

        val d = s.dialog as ProviderDialog.PlaintextConsent
        assertEquals(Provider.GROQ, d.provider)
        assertEquals("", sttKey(Provider.GROQ))
        assertFalse("a log line must not carry the key", d.toString().contains("gsk_secret"))
        assertTrue(messages.isEmpty())
        assertTrue(checked.isEmpty())
    }

    @Test fun `agreeing to unencrypted storage saves the key and checks it`() {
        val s = state()
        s.saveKey(Provider.GROQ, "gsk_secret_value_123456")
        waitFor("consent dialog") { s.dialog != null }
        show(s)
        compose.onNodeWithText("Store the key without encryption?").assertExists()
        compose.onNodeWithText("Store unencrypted").performClick()

        waitFor("result") { messages.size == 2 }

        assertEquals("gsk_secret_value_123456", sttKey(Provider.GROQ))
        assertNull("the dialog closed", s.dialog)
    }

    @Test fun `declining leaves no key, no consent and no dialog`() {
        val s = state()
        s.saveKey(Provider.GROQ, "gsk_secret_value_123456")
        waitFor("consent dialog") { s.dialog != null }
        show(s)

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertNull(s.dialog)
        assertEquals("", sttKey(Provider.GROQ))
        assertTrue(messages.isEmpty())
        assertTrue(checked.isEmpty())
        compose.onAllNodesWithText("Store the key without encryption?").assertCountEquals(0)
    }

    // ---- removing a key -------------------------------------------------------------------------

    @Test fun `removing a key asks first and names what will stop`() {
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "gsk_example_key_123456", Provider.GROQ))
        val s = state()
        s.dialog = ProviderDialog.RemoveKey(Provider.GROQ)
        show(s)

        compose.onNodeWithText("Remove the Groq key?").assertExists()
        compose.onNodeWithText("Verbatide will stop using Groq for transcription until you add a key again.").assertExists()
        assertEquals("nothing is removed before confirming", "gsk_example_key_123456", sttKey(Provider.GROQ))
    }

    @Test fun `confirming removes the key and says so`() {
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "gsk_example_key_123456", Provider.GROQ))
        val s = state()
        s.dialog = ProviderDialog.RemoveKey(Provider.GROQ)
        show(s)

        compose.onNodeWithText("Remove key").performClick()
        waitFor("message") { messages.isNotEmpty() }
        compose.waitForIdle()

        assertEquals("", sttKey(Provider.GROQ))
        assertEquals(listOf(str(com.julianrottenberg.verbatide.R.string.providers_msg_removed, "Groq")), messages.toList())
        assertNull(s.dialog)
    }

    @Test fun `cancelling the removal keeps the key`() {
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "gsk_example_key_123456", Provider.GROQ))
        val s = state()
        s.dialog = ProviderDialog.RemoveKey(Provider.GROQ)
        show(s)

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertEquals("gsk_example_key_123456", sttKey(Provider.GROQ))
        assertNull(s.dialog)
        assertTrue(messages.isEmpty())
    }

    @Test fun `on the cleanup screen the removal names cleanup`() {
        val s = state(Purpose.CHAT)
        s.dialog = ProviderDialog.RemoveKey(Provider.OPENAI)
        show(s)

        compose.onNodeWithText("Verbatide will stop using OpenAI for cleanup until you add a key again.").assertExists()
    }

    // ---- adding a provider to the chain ---------------------------------------------------------

    @Test fun `the add list offers providers not in the chain yet and says which already have a key`() {
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "mistral-key-123456789", Provider.MISTRAL))
        ProviderConfig.saveChain(prefs, Purpose.STT, listOf(Provider.GROQ))
        val s = state()
        runBlocking { s.loadKeys() }
        s.dialog = ProviderDialog.AddToChain
        show(s)

        compose.onNodeWithText("Add a transcription provider").assertExists()
        compose.onAllNodesWithText("Groq").assertCountEquals(0)
        compose.onNodeWithText("Mistral").assertExists()
        compose.onAllNodesWithText("Key set").assertCountEquals(1)
        compose.onNodeWithText("OpenAI").assertExists()
    }

    @Test fun `choosing a provider that has a key appends it to the chain and closes the list`() {
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "mistral-key-123456789", Provider.MISTRAL))
        ProviderConfig.saveChain(prefs, Purpose.STT, listOf(Provider.GROQ))
        val s = state()
        runBlocking { s.loadKeys() }
        s.dialog = ProviderDialog.AddToChain
        show(s)

        compose.onNodeWithText("Mistral").performClick()
        compose.waitForIdle()

        assertEquals(listOf(Provider.GROQ, Provider.MISTRAL), ProviderConfig.chain(prefs, Purpose.STT))
        assertNull(s.dialog)
    }

    @Test fun `closing the add list changes nothing`() {
        ProviderConfig.saveChain(prefs, Purpose.STT, listOf(Provider.GROQ))
        val s = state()
        s.dialog = ProviderDialog.AddToChain
        show(s)

        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()

        assertNull(s.dialog)
        assertEquals(listOf(Provider.GROQ), ProviderConfig.chain(prefs, Purpose.STT))
    }

    @Test fun `with every provider already in the chain the user is told instead of shown an empty list`() {
        ProviderConfig.saveChain(prefs, Purpose.STT, Purpose.STT.eligible())
        val s = state()
        s.dialog = ProviderDialog.AddToChain
        show(s)
        compose.waitForIdle()

        assertEquals(listOf(str(com.julianrottenberg.verbatide.R.string.providers_add_all_present)), messages.toList())
        assertNull(s.dialog)
        assertEquals(Purpose.STT.eligible(), ProviderConfig.chain(prefs, Purpose.STT))
    }
}

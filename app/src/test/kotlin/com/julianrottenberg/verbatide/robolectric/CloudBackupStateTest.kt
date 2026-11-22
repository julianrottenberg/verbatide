package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.BackupCrypto
import com.julianrottenberg.verbatide.CloudBackup
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.ui.screens.CloudBackupState
import com.julianrottenberg.verbatide.ui.screens.lastStatusText
import com.julianrottenberg.verbatide.ui.screens.serverSummary
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Backup-to-your-server state holder, against a WebDAV server on loopback.
 * The server and backup password dialogs hold text fields, which never settle
 * under Robolectric (see UiFlowsTest); the restore confirmation does not, and is
 * driven here.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class CloudBackupStateTest {
    @get:org.junit.Rule
    val compose = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val files = ConcurrentHashMap<String, String>()
    private val requests = CopyOnWriteArrayList<String>()
    private lateinit var server: HttpServer

    @Volatile private var putStatus = 201

    @Volatile private var getStatus = 0

    @Volatile private var gate: CountDownLatch? = null

    private val scope = CoroutineScope(Dispatchers.Default)
    private val messages = CopyOnWriteArrayList<String>()
    private val restoredSettings = CopyOnWriteArrayList<String>()
    private lateinit var state: CloudBackupState

    @Before fun setUp() {
        server =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { ex ->
                    val path = ex.requestURI.path
                    requests += ex.requestMethod + " " + path
                    gate?.await(10, TimeUnit.SECONDS)
                    val (code, out) =
                        when (ex.requestMethod) {
                            "PUT" -> {
                                val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                                if (putStatus in 200..299) files[path] = body
                                putStatus to ""
                            }
                            "GET" -> if (getStatus != 0) getStatus to "" else files[path]?.let { 200 to it } ?: (404 to "")
                            else -> 201 to ""
                        }
                    val bytes = out.toByteArray()
                    ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                start()
            }
        SecurePrefs.allowPlaintext(ctx)
        // No Android Keystore under Robolectric: History is kept unencrypted, which the user agreed to.
        LocalData.allowPlain(ctx)
        state = CloudBackupState(ctx, scope, { messages += it }, { restoredSettings += it })
    }

    @After fun tearDown() {
        gate?.countDown()
        server.stop(0)
        scope.cancel()
    }

    private fun configure(
        history: Boolean = true,
        keys: Boolean = false,
    ) {
        AppPrefs.of(ctx).edit()
            .putString(CloudBackup.KEY_URL, "http://127.0.0.1:${server.address.port}/dav/Verbatide")
            .putString(CloudBackup.KEY_USER, "me")
            .putBoolean(CloudBackup.KEY_INCLUDE_HISTORY, history)
            .putBoolean(CloudBackup.KEY_INCLUDE_KEYS, keys)
            .commit()
        assertTrue(SecurePrefs.putKey(ctx, CloudBackup.SLOT_SERVER_PASSWORD, "app-password-123"))
        assertTrue(SecurePrefs.putKey(ctx, CloudBackup.SLOT_BACKUP_PASSWORD, "correct horse battery"))
    }

    private fun waitFor(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for: $what (messages=$messages, requests=$requests)" }
            Thread.sleep(20)
        }
    }

    private fun str(
        id: Int,
        vararg a: Any,
    ) = ctx.getString(id, *a)

    private fun entry(
        ts: Long,
        text: String,
    ) = HistoryEntry(ts = ts, text = text, provider = "groq")

    private val backupFile get() = "/dav/Verbatide/${CloudBackup.FILE_NAME}"

    // ---- setup ----------------------------------------------------------------------------------

    @Test fun `backup counts as set up only with a server, a user and a long enough backup password`() {
        assertFalse(state.configured())

        configure()
        assertTrue(state.configured())

        assertTrue(SecurePrefs.putKey(ctx, CloudBackup.SLOT_BACKUP_PASSWORD, "short"))
        assertFalse("a password under the minimum is as good as none", state.configured())
    }

    @Test fun `the server row shows host and user, or that nothing is set up`() {
        assertEquals(str(R.string.backup_server_unset), serverSummary(ctx))

        configure()
        assertEquals("127.0.0.1 · me", serverSummary(ctx))

        AppPrefs.of(ctx).edit().putString(CloudBackup.KEY_URL, "not a url").commit()
        assertEquals(str(R.string.backup_server_unset), serverSummary(ctx))
    }

    // ---- backing up -----------------------------------------------------------------------------

    @Test fun `backing up uploads ciphertext, announces it, and refreshes the rows`() {
        configure()
        assertTrue(HistoryManager.append(ctx, entry(System.currentTimeMillis() - 1000, "a dictation"), HistoryManager.epoch()))
        val before = state.version

        state.backupNow()
        waitFor("done message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.backup_done)), messages.toList())
        assertFalse(state.busy)
        assertEquals(before + 1, state.version)
        val stored = files.getValue(backupFile)
        assertTrue(BackupCrypto.isEncrypted(stored))
        assertFalse(stored.contains("a dictation"))
        assertEquals(1, requests.count { it.startsWith("PUT") && it.endsWith(CloudBackup.FILE_NAME) })
    }

    @Test fun `a second tap while a backup runs is ignored`() {
        configure()
        gate = CountDownLatch(1)

        state.backupNow()
        waitFor("request in flight") { requests.isNotEmpty() }
        assertTrue(state.busy)
        state.backupNow()
        state.restore()
        gate!!.countDown()
        waitFor("done message") { messages.isNotEmpty() }
        Thread.sleep(200)

        assertEquals(listOf(str(R.string.backup_done)), messages.toList())
        assertEquals("only one upload happened", 1, requests.count { it.startsWith("PUT") })
        assertTrue("restore did not start behind the backup's back", requests.none { it.startsWith("GET") })
    }

    @Test fun `without a server the user is told to set it up and nothing is sent`() {
        state.backupNow()
        waitFor("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.backup_not_configured)), messages.toList())
        assertTrue(requests.isEmpty())
        assertFalse(state.busy)
    }

    @Test fun `a server that refuses the login is reported as that`() {
        configure()
        putStatus = 401

        state.backupNow()
        waitFor("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.backup_rejected)), messages.toList())
        assertFalse(state.busy)
    }

    @Test fun `a server error is reported with its reason, and recorded for the status row`() {
        configure()
        putStatus = 500

        state.backupNow()
        waitFor("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.backup_failed, "HTTP 500")), messages.toList())
        val status = lastStatusText(ctx)
        assertTrue(status, status.startsWith("Last try ") && status.endsWith("failed: HTTP 500"))
    }

    @Test fun `the status row says no backup yet, then when the last one worked`() {
        configure()
        assertEquals(str(R.string.backup_never), lastStatusText(ctx))

        state.backupNow()
        waitFor("message") { messages.isNotEmpty() }

        val status = lastStatusText(ctx)
        assertTrue(status, status.startsWith("Last backup "))
    }

    // ---- restoring ------------------------------------------------------------------------------

    @Test fun `restoring with no backup on the server says so`() {
        configure()

        state.restore()
        waitFor("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.backup_missing)), messages.toList())
        assertTrue(restoredSettings.isEmpty())
        assertFalse(state.busy)
    }

    @Test fun `restoring from a server that refuses the login says so`() {
        configure()
        getStatus = 401

        state.restore()
        waitFor("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.backup_rejected)), messages.toList())
    }

    @Test fun `a typed password that does not open the backup is reported, not asked for again`() {
        configure()
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)

        state.restore("not the password")
        waitFor("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.backup_wrong_password)), messages.toList())
        assertTrue(restoredSettings.isEmpty())
    }

    @Test fun `when the saved password no longer opens the backup the user is asked for the right one, silently`() {
        configure()
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)
        assertTrue(SecurePrefs.putKey(ctx, CloudBackup.SLOT_BACKUP_PASSWORD, "a different password"))

        state.restore()
        waitFor("restore finished") { requests.any { it.startsWith("GET") } && !state.busy }

        assertTrue("the password prompt replaces the error message", messages.isEmpty())
        assertTrue(restoredSettings.isEmpty())
    }

    private fun showDialogs() {
        compose.setContent { VerbatideTheme { state.Dialogs() } }
        compose.waitForIdle()
    }

    private fun restoreAndWaitForConfirmation() {
        state.restore()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Restore this backup?").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun `a fetched backup is confirmed before anything is applied, naming what it contains`() {
        configure(history = true, keys = true)
        val now = System.currentTimeMillis()
        assertTrue(HistoryManager.append(ctx, entry(now - 2000, "first"), HistoryManager.epoch()))
        assertTrue(HistoryManager.append(ctx, entry(now - 1000, "second"), HistoryManager.epoch()))
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)
        HistoryManager.clear(ctx)
        showDialogs()

        restoreAndWaitForConfirmation()

        compose.onNodeWithText("settings, tones and dictionary, API keys, 2 history entries", substring = true).assertExists()
        assertTrue("nothing is applied before the user agrees", restoredSettings.isEmpty())
        assertEquals(0, HistoryManager.count(ctx))
    }

    @Test fun `confirming adds the history, hands the settings over for review and reports the count`() {
        configure(history = true, keys = false)
        val now = System.currentTimeMillis()
        assertTrue(HistoryManager.append(ctx, entry(now - 2000, "first"), HistoryManager.epoch()))
        assertTrue(HistoryManager.append(ctx, entry(now - 1000, "second"), HistoryManager.epoch()))
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)
        HistoryManager.clear(ctx)
        showDialogs()
        restoreAndWaitForConfirmation()
        compose.onAllNodesWithText("API keys", substring = true).let { assertEquals("keys were not backed up", 0, it.fetchSemanticsNodes().size) }

        compose.onNodeWithText("Restore").performClick()
        waitFor("settings handed over") { restoredSettings.isNotEmpty() }

        assertEquals(2, HistoryManager.count(ctx))
        assertEquals(listOf("Added 2 history entries."), messages.toList())
        assertTrue("the settings go on as JSON, for the same review as a file import", org.json.JSONObject(restoredSettings.single()).length() > 0)
        compose.waitForIdle()
        compose.onAllNodesWithText("Restore this backup?").let { assertEquals(0, it.fetchSemanticsNodes().size) }
    }

    @Test fun `declining the confirmation applies nothing`() {
        configure(history = true)
        assertTrue(HistoryManager.append(ctx, entry(System.currentTimeMillis() - 1000, "first"), HistoryManager.epoch()))
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)
        HistoryManager.clear(ctx)
        showDialogs()
        restoreAndWaitForConfirmation()

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertTrue(restoredSettings.isEmpty())
        assertEquals(0, HistoryManager.count(ctx))
        assertTrue(messages.isEmpty())
        compose.onAllNodesWithText("Restore this backup?").let { assertEquals(0, it.fetchSemanticsNodes().size) }
    }

    @Test fun `a backup without history restores settings only and says nothing about history`() {
        configure(history = false)
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)
        showDialogs()
        restoreAndWaitForConfirmation()

        compose.onNodeWithText("Restore").performClick()
        waitFor("settings handed over") { restoredSettings.isNotEmpty() }

        assertTrue(messages.isEmpty())
    }

    @Test fun `with history switched off the backed-up history is not restored, and the user is told`() {
        configure(history = true)
        assertTrue(HistoryManager.append(ctx, entry(System.currentTimeMillis() - 1000, "first"), HistoryManager.epoch()))
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)
        HistoryManager.clear(ctx)
        AppPrefs.of(ctx).edit().putBoolean(HistoryManager.KEY_HISTORY_ENABLED, false).commit()
        showDialogs()
        restoreAndWaitForConfirmation()

        compose.onNodeWithText("Restore").performClick()
        waitFor("settings handed over") { restoredSettings.isNotEmpty() }

        assertEquals(listOf(str(R.string.backup_restore_history_off)), messages.toList())
        assertEquals(0, HistoryManager.count(ctx))
    }

    @Test fun `a restore with keys leaves the provider keys to the settings review, not to the history merge`() {
        configure(history = false, keys = true)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "gsk_example_key_123456", Provider.GROQ))
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)
        showDialogs()
        restoreAndWaitForConfirmation()
        compose.onNodeWithText("settings, tones and dictionary, API keys", substring = true).assertExists()

        compose.onNodeWithText("Restore").performClick()
        waitFor("settings handed over") { restoredSettings.isNotEmpty() }

        assertTrue("the keys travel in the settings JSON that goes through the review", restoredSettings.single().contains("gsk_example_key_123456"))
    }

    // ---- wording ----------------------------------------------------------------------------------

    @Test fun `every outcome has its own message`() {
        assertEquals(str(R.string.backup_done), state.describe(CloudBackup.Outcome.Done(0, 0, false)))
        assertEquals(str(R.string.backup_not_configured), state.describe(CloudBackup.Outcome.NotConfigured))
        assertEquals(str(R.string.backup_rejected), state.describe(CloudBackup.Outcome.Rejected))
        assertEquals(str(R.string.backup_missing), state.describe(CloudBackup.Outcome.Missing))
        assertEquals(str(R.string.backup_wrong_password), state.describe(CloudBackup.Outcome.WrongPassword))
        assertEquals("Backup failed: boom", state.describe(CloudBackup.Outcome.Failed("boom")))
    }
}

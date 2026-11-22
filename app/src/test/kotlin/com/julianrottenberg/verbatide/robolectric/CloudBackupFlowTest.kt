package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.BackupCrypto
import com.julianrottenberg.verbatide.CloudBackup
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.SecurePrefs
import com.sun.net.httpserver.HttpServer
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

/** A backup to a WebDAV server and back, through the real settings, key store and history. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class CloudBackupFlowTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val files = ConcurrentHashMap<String, String>()
    private lateinit var server: HttpServer

    @Before fun start() {
        server =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { ex ->
                    val path = ex.requestURI.path
                    val (code, out) =
                        when (ex.requestMethod) {
                            "PUT" -> {
                                files[path] = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                                201 to ""
                            }
                            "GET" -> files[path]?.let { 200 to it } ?: (404 to "")
                            else -> 201 to ""
                        }
                    val bytes = out.toByteArray()
                    ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                start()
            }
        // Robolectric has no Android Keystore: the user has agreed to plaintext.
        SecurePrefs.allowPlaintext(ctx)
        // No Android Keystore under Robolectric: History is kept unencrypted, which the user agreed to.
        LocalData.allowPlain(ctx)
        AppPrefs.of(ctx).edit()
            .putString(CloudBackup.KEY_URL, "http://127.0.0.1:${server.address.port}/dav/Verbatide")
            .putString(CloudBackup.KEY_USER, "me")
            .putBoolean(CloudBackup.KEY_INCLUDE_HISTORY, true)
            .putBoolean(CloudBackup.KEY_INCLUDE_KEYS, true)
            .putString("stt_language", "de")
            .commit()
        assertTrue(SecurePrefs.putKey(ctx, CloudBackup.SLOT_SERVER_PASSWORD, "app-password-123"))
        assertTrue(SecurePrefs.putKey(ctx, CloudBackup.SLOT_BACKUP_PASSWORD, "correct horse battery"))
        assertTrue(SecurePrefs.putSttApiKey(ctx, "gsk_example_key_123456", Provider.GROQ))
    }

    @After fun stop() = server.stop(0)

    private fun entry(
        ts: Long,
        text: String,
    ) = HistoryEntry(ts = ts, text = text, provider = "groq")

    @Test fun `a backup is encrypted, uploaded, and restores settings, keys and history`() {
        val now = System.currentTimeMillis()
        assertTrue(HistoryManager.append(ctx, entry(now - 2000, "first dictation"), HistoryManager.epoch()))
        assertTrue(HistoryManager.append(ctx, entry(now - 1000, "second dictation"), HistoryManager.epoch()))

        val done = CloudBackup.backupNow(ctx)
        assertTrue("$done", done is CloudBackup.Outcome.Done)

        // The server only ever holds ciphertext.
        val stored = files["/dav/Verbatide/${CloudBackup.FILE_NAME}"]!!
        assertTrue(BackupCrypto.isEncrypted(stored))
        assertFalse(stored.contains("gsk_example") || stored.contains("dictation") || stored.contains("stt_language"))

        // A new phone (here: an emptied history) gets everything back.
        HistoryManager.clear(ctx)
        val (outcome, payload) = CloudBackup.fetch(ctx)
        assertTrue("$outcome", outcome is CloudBackup.Outcome.Done)
        val p = payload!!
        assertTrue(p.withKeys)
        assertTrue(p.settingsJson.contains("gsk_example_key_123456"))
        assertTrue(p.settingsJson.contains("\"stt_language\""))
        assertEquals(2, HistoryManager.mergeRestored(ctx, p.history))
        assertEquals(2, HistoryManager.count(ctx))
        // Restoring again adds nothing twice.
        assertEquals(0, HistoryManager.mergeRestored(ctx, p.history))
    }

    @Test fun `the wrong backup password does not open the backup`() {
        assertTrue(CloudBackup.backupNow(ctx) is CloudBackup.Outcome.Done)
        assertEquals(CloudBackup.Outcome.WrongPassword, CloudBackup.fetch(ctx, password = "not the password").first)
    }

    @Test fun `the backup credentials never appear in a settings export`() {
        val json = CloudBackup.settingsJson(ctx, CloudBackup.providerKeys(ctx))
        assertFalse(json.contains("app-password-123"))
        assertFalse(json.contains("correct horse battery"))
        assertFalse(json.contains("webdav"))
    }
}

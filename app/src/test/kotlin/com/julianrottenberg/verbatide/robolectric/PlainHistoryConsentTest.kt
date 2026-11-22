package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.KeystoreStore
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.SetupStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A phone whose Keystore does not work can keep History only unencrypted.
 * That is the user's call: until they agree, nothing new is written there,
 * neither dictations nor recordings, and Home asks. What older versions
 * already wrote stays readable and deletable. Robolectric has no Android
 * Keystore, which is exactly that phone; a software key stands in for a
 * working one.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class PlainHistoryConsentTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(ctx)
    private val now = System.currentTimeMillis()

    private fun entry(
        text: String,
        ts: Long = now - 1000,
    ) = HistoryEntry(ts = ts, text = text, provider = "groq")

    private fun useNoStore() {
        SecurePrefs.setStoreForTest(null)
        LocalData.resetForTest()
    }

    private fun useStore() {
        val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        SecurePrefs.setStoreForTest(KeystoreStore(ctx.getSharedPreferences("test_keys", Context.MODE_PRIVATE), key))
        LocalData.resetForTest()
    }

    @Before fun start() = useNoStore()

    @After fun stop() {
        HistoryManager.clear(ctx)
        useNoStore()
    }

    @Test fun `nothing new goes into an unencrypted History until the user agrees`() {
        assertFalse(HistoryManager.append(ctx, entry("not yet"), HistoryManager.epoch()))
        assertFalse(HistoryManager.historyFile(ctx).exists())

        LocalData.allowPlain(ctx)

        assertTrue(HistoryManager.append(ctx, entry("agreed"), HistoryManager.epoch()))
        assertTrue(HistoryManager.historyFile(ctx).readText().startsWith("{"))
        assertEquals(listOf("agreed"), HistoryManager.load(ctx).map { it.text })
    }

    @Test fun `no recording is written unencrypted before the user agrees`() {
        prefs.edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, true).commit()

        assertNull(RecordingStore.savePcm(ctx, "a", ByteArray(3200)))
        assertEquals(0, RecordingStore.count(ctx))

        LocalData.allowPlain(ctx)
        assertNotNull(RecordingStore.savePcm(ctx, "a", ByteArray(3200)))
    }

    @Test fun `a restored backup is not written unencrypted before the user agrees`() {
        assertNull(HistoryManager.mergeRestored(ctx, listOf(entry("from the backup"))))
        assertFalse(HistoryManager.historyFile(ctx).exists())
    }

    @Test fun `an unencrypted History an older version wrote stays readable and deletable`() {
        HistoryManager.historyFile(ctx).writeText("""{"ts":${now - 1000},"text":"old dictation","provider":"groq"}""" + "\n")

        assertEquals(listOf("old dictation"), HistoryManager.load(ctx).map { it.text })
        assertTrue(HistoryManager.removeByTs(ctx, now - 1000))
        assertTrue(HistoryManager.load(ctx).isEmpty())
    }

    @Test fun `Home asks only on a phone that cannot encrypt, with History on, and until answered`() {
        assertTrue(SetupStatus.read(ctx).historyNeedsConsent)

        prefs.edit().putBoolean(HistoryManager.KEY_HISTORY_ENABLED, false).commit()
        assertFalse("History off: nothing would be written", SetupStatus.read(ctx).historyNeedsConsent)

        prefs.edit().putBoolean(HistoryManager.KEY_HISTORY_ENABLED, true).commit()
        LocalData.allowPlain(ctx)
        assertFalse("answered", SetupStatus.read(ctx).historyNeedsConsent)
    }

    @Test fun `a phone with a working Keystore is never asked and stores History encrypted`() {
        useStore()

        assertFalse(SetupStatus.read(ctx).historyNeedsConsent)
        assertTrue(HistoryManager.append(ctx, entry("sealed"), HistoryManager.epoch()))
        assertTrue(HistoryManager.historyFile(ctx).readText().startsWith("v1:"))
    }
}

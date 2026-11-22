package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.KeystoreStore
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.PendingRecording
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.SecretKey

/**
 * The audio of a failed cloud dictation, kept for a retry from History while
 * Keep recordings is off: written only encrypted, gone after its day or once
 * a retry works, and left alone by the "no recordings" sweep until then. A
 * software key stands in for the Keystore key (Robolectric has none).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class RetryAudioTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(ctx)
    private val now = System.currentTimeMillis()
    private val hour = 3600_000L

    private fun aesKey(): SecretKey = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun useStore() {
        SecurePrefs.setStoreForTest(KeystoreStore(ctx.getSharedPreferences("test_keys", Context.MODE_PRIVATE), aesKey()))
        LocalData.resetForTest()
    }

    private fun useNoStore() {
        SecurePrefs.setStoreForTest(null)
        LocalData.resetForTest()
    }

    private fun sealed(id: String) = File(RecordingStore.dir(ctx), "$id.wav.enc")

    /** A failed dictation's entry that owns the kept file [id], which goes at [until]. */
    private fun failedEntry(
        id: String,
        until: Long,
        ts: Long = now - hour,
    ): HistoryEntry {
        assertEquals(id, RecordingStore.savePcm(ctx, id, ByteArray(3200)))
        return HistoryEntry(ts = ts, text = "", provider = "groq", failure = "HTTP 503", recording = id, durMs = 100, audioUntil = until)
    }

    private fun append(e: HistoryEntry) = assertTrue(HistoryManager.append(ctx, e, HistoryManager.epoch()))

    private fun stored(ts: Long) = HistoryManager.load(ctx).single { it.ts == ts }

    @Before fun start() {
        useStore()
        prefs.edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, false).putBoolean(HistoryManager.KEY_HISTORY_ENABLED, true).commit()
    }

    @After fun stop() {
        HistoryManager.clear(ctx)
        useNoStore()
    }

    // ---------- keeping it ----------

    @Test fun `with Keep recordings off, a failed dictation's audio is kept encrypted for its entry`() {
        val rec = PendingRecording(ctx)

        assertTrue(rec.keepForRetry(ByteArray(32_000), owner = 1))

        val id = rec.id!!
        assertTrue(sealed(id).isFile)
        assertFalse(File(RecordingStore.dir(ctx), "$id.wav").exists())
        val e = rec.entry("", "groq", "whisper", null, 0, 0)
        assertEquals(id, e.recording)
        assertEquals(1000, e.durMs)
    }

    @Test fun `a phone that cannot encrypt keeps nothing for a retry`() {
        useNoStore()
        val rec = PendingRecording(ctx)

        assertFalse(rec.keepForRetry(ByteArray(32_000), owner = 1))

        assertNull(rec.id)
        assertEquals(0, RecordingStore.count(ctx))
    }

    @Test fun `with History off nothing is kept for a retry, since nothing could retry it`() {
        prefs.edit().putBoolean(HistoryManager.KEY_HISTORY_ENABLED, false).commit()

        assertFalse(PendingRecording(ctx).keepForRetry(ByteArray(32_000), owner = 1))
        assertEquals(0, RecordingStore.count(ctx))
    }

    @Test fun `with Keep recordings on, the usual keeping applies and nothing extra is written`() {
        prefs.edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, true).commit()

        assertFalse(PendingRecording(ctx).keepForRetry(ByteArray(32_000), owner = 1))
        assertEquals(0, RecordingStore.count(ctx))
    }

    // ---------- its day ----------

    @Test fun `when its day is up the audio is deleted and the entry forgets it`() {
        val e = failedEntry("old", until = now - 1)
        append(e)

        HistoryManager.expireRetryAudio(ctx, now)

        assertFalse(sealed("old").exists())
        val after = stored(e.ts)
        assertEquals("", after.recording)
        assertEquals(0, after.durMs)
        assertEquals(0L, after.audioUntil)
        assertEquals("the failure stays in History", "HTTP 503", after.failure)
    }

    @Test fun `within its day the audio stays`() {
        val e = failedEntry("fresh", until = now + hour)
        append(e)

        HistoryManager.expireRetryAudio(ctx, now)

        assertTrue(sealed("fresh").isFile)
        assertEquals("fresh", stored(e.ts).recording)
    }

    @Test fun `opening History or starting the service deletes audio whose day is up`() {
        val e = failedEntry("old", until = now + hour)
        append(e)

        HistoryManager.tidy(ctx, now + 2 * hour)

        assertFalse(sealed("old").exists())
        assertEquals("", stored(e.ts).recording)
    }

    @Test fun `the next expiry is known without reading History`() {
        assertEquals(0L, HistoryManager.retryAudioDue(ctx))
        append(failedEntry("later", until = now + 2 * hour, ts = now - 2 * hour))
        append(failedEntry("sooner", until = now + hour))

        assertEquals(now + hour, HistoryManager.retryAudioDue(ctx))

        HistoryManager.expireRetryAudio(ctx, now + hour)
        assertEquals(now + 2 * hour, HistoryManager.retryAudioDue(ctx))
        HistoryManager.expireRetryAudio(ctx, now + 2 * hour)
        assertEquals(0L, HistoryManager.retryAudioDue(ctx))
    }

    @Test fun `with Keep recordings off, the next dictation leaves retry audio alone but removes other files`() {
        append(failedEntry("retry", until = now + hour))
        assertEquals("stray", RecordingStore.savePcm(ctx, "stray", ByteArray(3200)))

        append(HistoryEntry(ts = now, text = "next dictation", provider = "groq"))

        assertTrue(sealed("retry").isFile)
        assertFalse(sealed("stray").exists())
    }

    @Test fun `delete all removes retry audio too`() {
        append(failedEntry("retry", until = now + hour))

        assertTrue(HistoryManager.clear(ctx))

        assertFalse(sealed("retry").exists())
        assertEquals(0L, HistoryManager.retryAudioDue(ctx))
    }
}

package com.julianrottenberg.verbatide

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Encryption of the history and the kept recordings at rest, on the real
 * Android Keystore. The data key is wrapped by [KeystoreStore]; the JVM tests
 * use an in-memory key, so only here does the whole chain run: Keystore key,
 * wrapped data key, sealed history line, sealed recording segments.
 *
 * Everything goes through the production entry points ([LocalData.access],
 * [HistoryManager.append], [RecordingStore.savePcm]). These tests use the app's
 * real files, so each one adds its own entry or recording under a unique id
 * and removes exactly that again.
 */
@RunWith(AndroidJUnit4::class)
class AtRestEncryptionInstrumentedTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val stamp = System.currentTimeMillis()
    private val recordingIds = mutableListOf<String>()
    private var historyTs: Long? = null

    @Before
    fun setUp() {
        assumeTrue("history is switched off in this app's settings", HistoryManager.enabled(AppPrefs.of(ctx)))
        // Another test class may have left a cached key from before a reset.
        LocalData.resetForTest()
    }

    @After
    fun cleanUp() {
        historyTs?.let { HistoryManager.removeByTs(ctx, it) }
        recordingIds.forEach {
            RecordingStore.releaseInFlight(it)
            RecordingStore.delete(ctx, it)
        }
    }

    private fun ready(): LocalDataCrypto {
        val access = LocalData.access(ctx)
        assertTrue("the data key must be available through the Keystore, got $access", access is LocalData.Access.Ready)
        return (access as LocalData.Access.Ready).crypto
    }

    private fun newRecordingId(suffix: String): String =
        "instrumented-$stamp-$suffix".also {
            recordingIds += it
            // A prune (the service sweeps orphans when it connects) must not take it.
            RecordingStore.registerInFlight(it)
        }

    /** A recognisable pattern longer than two 64 KiB segments, so the segment bookkeeping is exercised. */
    private fun pcm(): ByteArray = ByteArray(170_000) { (it * 31 + it / 251).toByte() }

    private fun wavOf(pcm: ByteArray) = WavWriter.header(pcm.size) + pcm

    private fun entry(text: String) = HistoryEntry(ts = stamp, text = text, provider = "instrumented-test", model = "none", sttMs = 12, durMs = 1500)

    @Test
    fun dataKeyIsAvailableAndLivesOnlyInTheEncryptedStore() {
        ready()
        val store = SecurePrefs.storeOrNull(ctx, retryNow = true)
        assertNotNull("the encrypted key store must open", store)
        assertTrue("the data key is in the key store's slot", store!!.contains(LocalData.SLOT))
        val keyBase64 = store.get(LocalData.SLOT)!!
        assertEquals("a 256-bit key, base64 encoded", 32, java.util.Base64.getDecoder().decode(keyBase64).size)
        for (name in listOf(AppPrefs.NAME, KeystoreStore.FILE_NAME)) {
            val f = File(ctx.dataDir, "shared_prefs/$name.xml")
            assertFalse("the data key must not be readable in $name.xml", f.exists() && f.readText().contains(keyBase64))
        }
        assertFalse(
            "and not in files/ either",
            ctx.filesDir.walkTopDown().filter { it.isFile && it.length() < 4_000_000 }.any { runCatching { it.readText() }.getOrDefault("").contains(keyBase64) },
        )
    }

    @Test
    fun historyEntryIsASealedLineOnDiskAndReadsBackUnchanged() {
        ready()
        val marker = "ATREST-MARKER-$stamp"
        val e = entry("Transcript with a $marker inside, ünïcode included.")
        historyTs = e.ts
        assertTrue("the entry was written", HistoryManager.append(ctx, e))

        val file = HistoryManager.historyFile(ctx)
        val lines = file.readLines().filter { it.isNotBlank() }
        assertTrue("every line of the history is sealed", lines.all { LocalDataCrypto.isSealedLine(it) })
        assertFalse("the transcript is not on disk in the clear", file.readText().contains(marker))
        assertFalse(file.readText().contains("instrumented-test"))

        val back = HistoryManager.load(ctx).firstOrNull { it.ts == e.ts }
        assertEquals("the same entry comes back through the normal path", e, back)
    }

    @Test
    fun aSealedLineDoesNotOpenUnderAnotherKeyOrWhenChanged() {
        val crypto = ready()
        val line = crypto.sealLine("""{"ts":1}""")
        assertTrue(LocalDataCrypto.isSealedLine(line))
        assertEquals("""{"ts":1}""", crypto.openLine(line))
        try {
            LocalDataCrypto(LocalDataCrypto.newKey()).openLine(line)
            org.junit.Assert.fail("a line must not open under a different key")
        } catch (_: LocalDataCrypto.Unreadable) {
        }
        val flipped = line.dropLast(6) + (if (line[line.length - 6] == 'A') "B" else "A") + line.takeLast(5)
        try {
            crypto.openLine(flipped)
            org.junit.Assert.fail("a changed line must not open")
        } catch (_: LocalDataCrypto.Unreadable) {
        }
    }

    @Test
    fun keptRecordingIsSealedOnDiskAndReadsBackAsTheOriginal() {
        ready()
        val id = newRecordingId("a")
        val pcm = pcm()
        assertEquals(id, RecordingStore.savePcm(ctx, id, pcm))

        val file = RecordingStore.fileFor(ctx, id)
        assertTrue("written as .wav.enc, not .wav", file.name.endsWith(".wav.enc"))
        assertFalse("no plain copy next to it", File(RecordingStore.dir(ctx), "$id.wav").exists())
        val raw = file.readBytes()
        assertFalse("not a RIFF header", String(raw, 0, 4, Charsets.ISO_8859_1) == "RIFF")
        assertFalse("no WAVE tag anywhere near the start", String(raw, 0, 64, Charsets.ISO_8859_1).contains("WAVE"))
        assertTrue("segments add a tag each", raw.size > pcm.size + 44)
        assertFalse("the PCM is not in the file in the clear", indexOf(raw, pcm.copyOfRange(1000, 1064)) >= 0)

        val wav = RecordingStore.read(ctx, id)
        assertNotNull(wav)
        assertArrayEquals("the WAV comes back whole", wavOf(pcm), wav)
        assertArrayEquals("and its PCM is the original", pcm, wav!!.copyOfRange(44, wav.size))

        RecordingStore.openSource(ctx, id)!!.use { src ->
            assertEquals(wavOf(pcm).size.toLong(), src.size)
        }
    }

    @Test
    fun aTruncatedOrRenamedRecordingDoesNotOpen() {
        ready()
        val id = newRecordingId("b")
        RecordingStore.savePcm(ctx, id, pcm())
        val sealed = RecordingStore.fileFor(ctx, id).readBytes()

        // Cut off at the end (a segment boundary or not): never a partial result.
        val truncated = newRecordingId("c")
        File(RecordingStore.dir(ctx), "$truncated.wav.enc").writeBytes(sealed.copyOf(sealed.size - 20))
        assertNull(RecordingStore.read(ctx, truncated))

        // The same bytes under another entry's id: bound to the id, so refused.
        val renamed = newRecordingId("d")
        File(RecordingStore.dir(ctx), "$renamed.wav.enc").writeBytes(sealed)
        assertNull(RecordingStore.read(ctx, renamed))

        // One flipped byte in the middle.
        val flipped = newRecordingId("e")
        File(RecordingStore.dir(ctx), "$flipped.wav.enc").writeBytes(sealed.copyOf().also { it[sealed.size / 2] = (it[sealed.size / 2].toInt() xor 1).toByte() })
        assertNull(RecordingStore.read(ctx, flipped))

        // The original is still fine.
        assertNotNull(RecordingStore.read(ctx, id))
    }

    @Test
    fun dataStillOpensAfterTheInMemoryKeyIsDroppedAndReopenedFromTheKeystore() {
        val before = ready()
        val e = entry("Survives a restart ${stamp}")
        historyTs = e.ts
        assertTrue(HistoryManager.append(ctx, e))
        val id = newRecordingId("f")
        val pcm = pcm()
        RecordingStore.savePcm(ctx, id, pcm)
        val line = HistoryManager.historyFile(ctx).readLines().last { it.isNotBlank() }

        // What a process restart does: the cached key is gone, so the next
        // access reads the slot from the Keystore store and decrypts it there.
        LocalData.resetForTest()
        val after = ready()
        assertNotSame("a new key object was made from the Keystore", before, after)

        assertTrue("an old sealed line opens under the reopened key", after.openLine(line).contains("Survives a restart"))
        assertEquals(e, HistoryManager.load(ctx).firstOrNull { it.ts == e.ts })
        assertArrayEquals(wavOf(pcm), RecordingStore.read(ctx, id))
    }

    /**
     * With Keep recordings off, a failed dictation's audio is kept for a
     * retry: sealed under the Keystore-wrapped key, readable, and gone (file
     * and reference) once its time is up.
     */
    @Test
    fun aFailedDictationsAudioIsKeptSealedForARetryAndGoesWhenItsDayIsUp() {
        ready()
        val prefs = AppPrefs.of(ctx)
        val keepWas = prefs.getBoolean(RecordingStore.KEY_KEEP_AUDIO, RecordingStore.DEF_KEEP_AUDIO)
        prefs.edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, false).commit()
        try {
            val pcm = pcm()
            val rec = PendingRecording(ctx)
            assertTrue("kept for a retry", rec.keepForRetry(pcm, owner = stamp))
            val id = rec.id!!.also { recordingIds += it }
            assertTrue(File(RecordingStore.dir(ctx), "$id.wav.enc").isFile)
            assertFalse("never plain", File(RecordingStore.dir(ctx), "$id.wav").exists())
            assertArrayEquals(wavOf(pcm), RecordingStore.read(ctx, id))

            // Its entry, already past its time.
            val e = rec.entry("", "instrumented-test", "none", null, 0, 0).copy(ts = stamp, failure = "HTTP 503", audioUntil = stamp - 1)
            historyTs = e.ts
            assertTrue(HistoryManager.append(ctx, e, HistoryManager.epoch()))
            assertTrue(RecordingStore.exists(ctx, id))

            HistoryManager.expireRetryAudio(ctx, System.currentTimeMillis())

            assertFalse(RecordingStore.exists(ctx, id))
            assertEquals("", HistoryManager.load(ctx).single { it.ts == e.ts }.recording)
        } finally {
            prefs.edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, keepWas).commit()
        }
    }

    private fun indexOf(
        haystack: ByteArray,
        needle: ByteArray,
    ): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

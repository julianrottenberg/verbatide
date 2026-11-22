package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.CloudBackup
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.KeystoreStore
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.LocalDataCrypto
import com.julianrottenberg.verbatide.PendingRecording
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.SettingsBackup
import com.julianrottenberg.verbatide.WavWriter
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.SecretKey

/**
 * The data key, the sealed history and the sealed recordings, with a software
 * key standing in for the Keystore key (Robolectric has no Android Keystore),
 * through the real managers and files.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class LocalDataTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val file: File get() = HistoryManager.historyFile(ctx)

    private fun keyPrefs() = ctx.getSharedPreferences("test_keys", Context.MODE_PRIVATE)

    private fun useStoreWith(key: SecretKey): KeystoreStore =
        KeystoreStore(keyPrefs(), key).also {
            SecurePrefs.setStoreForTest(it)
            LocalData.resetForTest()
        }

    private fun useNoStore() {
        SecurePrefs.setStoreForTest(null)
        LocalData.resetForTest()
    }

    private fun aesKey(): SecretKey = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun entry(
        ts: Long,
        text: String,
        recording: String = "",
    ) = HistoryEntry(ts = base + ts, text = text, provider = "test", recording = recording)

    // Recent, or the 90-day retention drops the entry the moment it is appended.
    private val base = System.currentTimeMillis() - 3_600_000L

    private fun lines() = file.readLines().filter { it.isNotBlank() }

    @Before fun start() {
        AppPrefs.of(ctx).edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, true).commit()
    }

    @After fun stop() {
        SecurePrefs.setStoreForTest(null)
        LocalData.resetForTest()
    }

    // ---------- history ----------

    @Test fun `history is written sealed and the data key lives in a slot of the key store`() {
        val store = useStoreWith(aesKey())
        assertTrue(HistoryManager.append(ctx, entry(1, "my secret dictation")))
        assertTrue(lines().all { it.startsWith("v1:") })
        assertFalse(file.readText().contains("secret"))
        assertTrue(store.contains(LocalData.SLOT))
        assertEquals(listOf("my secret dictation"), HistoryManager.load(ctx).map { it.text })
        assertEquals(1, HistoryManager.count(ctx))
        assertEquals("my secret dictation", HistoryManager.latest(ctx)?.text)
        assertEquals(listOf("my secret dictation"), HistoryManager.search(ctx, "SECRET").entries.map { it.text })
        assertEquals(1, HistoryManager.page(ctx, 0).entries.size)
    }

    @Test fun `plain history of an older version is converted once and nothing is lost`() {
        file.writeText(
            (1..3).joinToString("\n", postfix = "\n") { """{"ts":${base + it},"text":"old $it","provider":"p"}""" },
        )
        useStoreWith(aesKey())
        assertEquals(listOf("old 3", "old 2", "old 1"), HistoryManager.load(ctx).map { it.text })
        assertTrue("converted by the first use", lines().all { it.startsWith("v1:") })
        assertEquals(3, lines().size)
        assertFalse(file.readText().contains("old "))
        assertTrue(HistoryManager.append(ctx, entry(10, "new")))
        assertEquals(4, HistoryManager.count(ctx))
        assertEquals(listOf("old 2"), HistoryManager.search(ctx, "old 2").entries.map { it.text })
    }

    @Test fun `restored entries and backups work on decrypted entries`() {
        useStoreWith(aesKey())
        assertTrue(HistoryManager.append(ctx, entry(1, "one")))
        val backup = HistoryManager.toBackupJson(HistoryManager.load(ctx)).toString()
        assertTrue("a backup is built from readable entries (and encrypted as a whole by BackupCrypto)", backup.contains("one"))
        assertEquals(1, HistoryManager.mergeRestored(ctx, listOf(entry(2, "restored"), entry(1, "one"))))
        assertTrue(lines().all { it.startsWith("v1:") })
        assertEquals(listOf("restored", "one"), HistoryManager.load(ctx).map { it.text })
    }

    // ---------- the data key is not an API key ----------

    @Test fun `the data key never appears in exports, key lists, backups or the key API`() {
        val store = useStoreWith(aesKey())
        assertTrue(SecurePrefs.putSttApiKey(ctx, "sk-test-0123456789", Provider.GROQ))
        assertTrue(HistoryManager.append(ctx, entry(1, "x")))
        val stored = store.get(LocalData.SLOT)!!

        val keys = CloudBackup.providerKeys(ctx)
        assertEquals(setOf("stt_api_key_groq"), keys.keys)
        assertFalse(keys.values.any { it == stored })
        val settings = CloudBackup.settingsJson(ctx, keys)
        assertFalse(settings.contains(LocalData.SLOT))
        assertFalse(settings.contains(stored))
        val payload = CloudBackup.buildPayload(settings, HistoryManager.load(ctx), withKeys = true, now = 1L)
        assertFalse(payload.contains(LocalData.SLOT))
        assertFalse(payload.contains(stored))

        assertEquals("", SecurePrefs.getKey(ctx, LocalData.SLOT))
        assertFalse("the key API refuses the slot", SecurePrefs.putKey(ctx, LocalData.SLOT, "something-long-enough"))
        assertEquals(stored, store.get(LocalData.SLOT))
        assertFalse(SettingsBackup.isSecretKey(LocalData.SLOT))
        val plan = SettingsBackup.plan(AppPrefs.of(ctx), """{"secrets":{"${LocalData.SLOT}":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}}""")
        assertTrue(plan.secretSlots.isEmpty())
        assertEquals(listOf(LocalData.SLOT), plan.rejected.map { it.key })
        assertFalse("redaction still covers the key", SecurePrefs.redact("echo $stored end").contains(stored))
        assertFalse(SecurePrefs.redact("401 sk-test-0123456789").contains("sk-test-0123456789"))
    }

    // ---------- the key is gone ----------

    @Test fun `a key that cannot be decrypted sets the history aside untouched, starts fresh and says so once`() {
        useStoreWith(aesKey())
        for (i in 1..3) HistoryManager.append(ctx, entry(i.toLong(), "kept $i"))
        val before = file.readBytes()

        // The Keystore key was reset: the slot is still there but opens under no key we have.
        useStoreWith(aesKey())
        assertEquals("fresh history", 0, HistoryManager.count(ctx))
        val locked = File(file.parentFile, file.name + ".locked")
        assertTrue(locked.isFile)
        assertArrayEquals("moved, not changed", before, locked.readBytes())
        assertFalse(File(file.parentFile, file.name + ".corrupt").exists())
        assertTrue(LocalData.lockedNoticePending(ctx))

        assertTrue(HistoryManager.append(ctx, entry(10, "after")))
        assertEquals(listOf("after"), HistoryManager.load(ctx).map { it.text })
        assertArrayEquals("still untouched", before, locked.readBytes())
        assertTrue("the notice stays until dismissed", LocalData.lockedNoticePending(ctx))
        LocalData.dismissLockedNotice(ctx)
        assertFalse(LocalData.lockedNoticePending(ctx))

        assertTrue(HistoryManager.clear(ctx))
        assertFalse("Delete all removes the locked file", locked.exists())
    }

    @Test fun `a missing slot with sealed history is a lost key too`() {
        val store = useStoreWith(aesKey())
        HistoryManager.append(ctx, entry(1, "kept"))
        val before = file.readBytes()
        store.remove(LocalData.SLOT)
        LocalData.resetForTest()
        assertEquals(0, HistoryManager.count(ctx))
        assertArrayEquals(before, File(file.parentFile, file.name + ".locked").readBytes())
        assertTrue(LocalData.lockedNoticePending(ctx))
    }

    @Test fun `a missing slot with no sealed data is just a first run`() {
        useStoreWith(aesKey())
        assertTrue(HistoryManager.append(ctx, entry(1, "first")))
        assertFalse(LocalData.lockedNoticePending(ctx))
        assertTrue(File(file.parentFile, file.name + ".locked").let { !it.exists() })
    }

    @Test fun `a key store that fails right now is not a lost key`() {
        val good = aesKey()
        useStoreWith(good)
        HistoryManager.append(ctx, entry(1, "kept"))
        val before = file.readBytes()

        // A Keystore that errors (not a bad tag): the slot may well open later.
        val broken =
            object : SecretKey {
                override fun getAlgorithm() = "AES"

                override fun getFormat() = "RAW"

                override fun getEncoded(): ByteArray? = null
            }
        useStoreWith(broken)
        assertFalse("nothing is written next to sealed data", HistoryManager.append(ctx, entry(2, "while down")))
        assertEquals(emptyList<HistoryEntry>(), HistoryManager.load(ctx))
        assertArrayEquals(before, file.readBytes())
        assertFalse(File(file.parentFile, file.name + ".locked").exists())
        assertFalse(LocalData.lockedNoticePending(ctx))

        // And with no store at all while sealed data exists.
        useNoStore()
        assertFalse(HistoryManager.append(ctx, entry(3, "still down")))
        assertArrayEquals(before, file.readBytes())

        // It works again: everything is there.
        useStoreWith(good)
        assertEquals(listOf("kept"), HistoryManager.load(ctx).map { it.text })
        assertTrue(HistoryManager.append(ctx, entry(4, "back")))
        assertEquals(2, HistoryManager.count(ctx))
    }

    @Test fun `without a working encrypted store history and recordings are plain once the user agreed`() {
        useNoStore()
        LocalData.allowPlain(ctx)
        assertTrue(HistoryManager.append(ctx, entry(1, "plain dictation")))
        assertTrue(file.readText().startsWith("{"))
        assertEquals("plain dictation", HistoryManager.latest(ctx)?.text)
        assertEquals("a", RecordingStore.savePcm(ctx, "a", ByteArray(3200)))
        assertTrue(File(RecordingStore.dir(ctx), "a.wav").isFile)
        assertFalse(File(RecordingStore.dir(ctx), "a.wav.enc").exists())
        assertEquals(44 + 3200, RecordingStore.read(ctx, "a")!!.size)

        // Once the store works, the plain history is converted; the plain recording stays readable.
        useStoreWith(aesKey())
        assertEquals("plain dictation", HistoryManager.latest(ctx)?.text)
        assertTrue(lines().all { it.startsWith("v1:") })
        assertEquals(44 + 3200, RecordingStore.read(ctx, "a")!!.size)
    }

    // ---------- recordings ----------

    @Test fun `a recording is written sealed and no plaintext copy is left`() {
        useStoreWith(aesKey())
        val pcm = ByteArray(32_000) { (it * 7).toByte() }
        assertEquals("rec", RecordingStore.savePcm(ctx, "rec", pcm))
        val dir = RecordingStore.dir(ctx)
        assertEquals(listOf("rec.wav.enc"), dir.list()!!.toList())
        assertFalse(String(File(dir, "rec.wav.enc").readBytes(), Charsets.ISO_8859_1).contains("RIFF"))
        assertArrayEquals(WavWriter.encode(pcm), RecordingStore.read(ctx, "rec"))
        assertTrue(RecordingStore.exists(ctx, "rec"))

        // Another entry's id does not open it.
        File(dir, "rec.wav.enc").copyTo(File(dir, "other.wav.enc"))
        assertNull(RecordingStore.read(ctx, "other"))
        // The whole-file variant too.
        assertEquals("whole", RecordingStore.save(ctx, "whole", WavWriter.encode(pcm)))
        assertArrayEquals(WavWriter.encode(pcm), RecordingStore.read(ctx, "whole"))
    }

    @Test fun `a legacy plain recording is still readable next to sealed ones`() {
        useStoreWith(aesKey())
        val legacy = WavWriter.encode(ByteArray(3200) { 5 })
        File(RecordingStore.dir(ctx), "old.wav").writeBytes(legacy)
        RecordingStore.savePcm(ctx, "new", ByteArray(3200))
        assertArrayEquals(legacy, RecordingStore.read(ctx, "old"))
        assertEquals(setOf("old", "new"), RecordingStore.existingIds(ctx))
        assertEquals(2, RecordingStore.count(ctx))
        assertTrue(RecordingStore.fileFor(ctx, "old").name.endsWith(".wav"))
        assertTrue(RecordingStore.fileFor(ctx, "new").name.endsWith(".wav.enc"))
        assertTrue(RecordingStore.bytesUsed(ctx) > 0)
    }

    @Test fun `playback opens sealed and legacy recordings for random access`() {
        useStoreWith(aesKey())
        val pcm = ByteArray(200_000) { (it * 3).toByte() }
        RecordingStore.savePcm(ctx, "new", pcm)
        val legacy = WavWriter.encode(pcm)
        File(RecordingStore.dir(ctx), "old.wav").writeBytes(legacy)
        for (id in listOf("new", "old")) {
            RecordingStore.openSource(ctx, id)!!.use { src ->
                assertEquals(legacy.size.toLong(), src.size)
                val t = ByteArray(100)
                assertEquals(100, src.readAt(65_530, t, 0, 100))
                assertArrayEquals(legacy.copyOfRange(65_530, 65_630), t)
            }
        }
        assertNull(RecordingStore.openSource(ctx, "missing"))
        val sealed = File(RecordingStore.dir(ctx), "new.wav.enc")
        sealed.writeBytes(sealed.readBytes().copyOf(sealed.length().toInt() - 1))
        assertNull("a cut file does not open", RecordingStore.openSource(ctx, "new"))
        assertNull(RecordingStore.read(ctx, "new"))
    }

    @Test fun `prune, delete and clear handle both extensions and in-flight files`() {
        useStoreWith(aesKey())
        val dir = RecordingStore.dir(ctx)
        File(dir, "plain-kept.wav").writeBytes(ByteArray(100))
        File(dir, "plain-orphan.wav").writeBytes(ByteArray(100))
        RecordingStore.savePcm(ctx, "sealed-kept", ByteArray(100))
        RecordingStore.savePcm(ctx, "sealed-orphan", ByteArray(100))
        RecordingStore.savePcm(ctx, "sealed-flying", ByteArray(100))
        File(dir, "half.wav.enc.tmp").writeBytes(ByteArray(3))
        RecordingStore.registerInFlight("sealed-flying")
        RecordingStore.prune(ctx, listOf("plain-kept", "sealed-kept"), 10)
        RecordingStore.releaseInFlight("sealed-flying")
        assertEquals(setOf("plain-kept", "sealed-kept", "sealed-flying"), RecordingStore.existingIds(ctx))
        assertFalse(File(dir, "half.wav.enc.tmp").exists())

        // The cap drops the oldest of either kind.
        File(dir, "plain-kept.wav").setLastModified(1_000L)
        RecordingStore.prune(ctx, listOf("plain-kept", "sealed-kept"), 1)
        assertEquals(setOf("sealed-kept"), RecordingStore.existingIds(ctx))

        RecordingStore.savePcm(ctx, "x", ByteArray(10))
        File(dir, "y.wav").writeBytes(ByteArray(10))
        RecordingStore.delete(ctx, "x")
        RecordingStore.delete(ctx, "y")
        assertEquals(setOf("sealed-kept"), RecordingStore.existingIds(ctx))
        assertTrue(RecordingStore.clear(ctx))
        assertEquals(0, RecordingStore.count(ctx))
        assertEquals(0, dir.list()!!.size)
    }

    @Test fun `a pending recording keeps sealed audio and the entry points at it`() {
        useStoreWith(aesKey())
        val rec = PendingRecording(ctx)
        rec.save(ByteArray(32_000), owner = 1)
        val id = rec.id!!
        assertTrue(File(RecordingStore.dir(ctx), "$id.wav.enc").isFile)
        val e = rec.entry("hello", "on-device", "m", null, 0, 0)
        assertEquals(id, e.recording)
        assertEquals(1000, e.durMs)
        assertEquals(44 + 32_000, RecordingStore.read(ctx, id)!!.size)
        rec.discard(1)
        val deadline = System.currentTimeMillis() + 5_000
        while (RecordingStore.exists(ctx, id) && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertFalse(RecordingStore.exists(ctx, id))
    }

    @Test fun `with the key lost, sealed recordings stop opening and the notice is raised`() {
        useStoreWith(aesKey())
        RecordingStore.savePcm(ctx, "rec", ByteArray(3200))
        useStoreWith(aesKey())
        assertNull("unreadable, never a partial result", RecordingStore.read(ctx, "rec"))
        assertTrue(LocalData.lockedNoticePending(ctx))
        assertNotNull(RecordingStore.savePcm(ctx, "fresh", ByteArray(3200)))
        assertEquals(44 + 3200, RecordingStore.read(ctx, "fresh")!!.size)
    }

    @Test fun `a sealed recording is refused while the store is down and a plain one is not written next to it`() {
        val good = aesKey()
        useStoreWith(good)
        RecordingStore.savePcm(ctx, "rec", ByteArray(3200))
        useNoStore()
        assertNull(RecordingStore.savePcm(ctx, "later", ByteArray(3200)))
        assertNull(RecordingStore.read(ctx, "rec"))
        assertEquals(setOf("rec"), RecordingStore.existingIds(ctx))
        useStoreWith(good)
        assertEquals(44 + 3200, RecordingStore.read(ctx, "rec")!!.size)
    }

    @Test fun `the crypto seam takes a plain key`() {
        val c = LocalDataCrypto(aesKey())
        assertEquals("x", c.openLine(c.sealLine("x")))
    }
}

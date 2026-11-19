package com.julianrottenberg.verbatide

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64

/** The sealed formats, with a software AES key standing in for the data key. */
class LocalDataCryptoTest {
    private val crypto = LocalDataCrypto(LocalDataCrypto.newKey())

    private fun entry(
        ts: Long,
        text: String,
    ) = HistoryEntry(ts = ts, text = text, provider = "test")

    private fun ts(i: Int) = 1_700_000_000_000L + i

    private fun tempFile(): File = Files.createTempDirectory("sealed-test").toFile().resolve("history.json")

    private fun store(
        file: File,
        codec: HistoryCodec = HistoryCodec.Sealed(crypto),
    ) = HistoryManager.HistoryStore(file, FakePrefs(), codec)

    // ---------- the line format ----------

    @Test fun `a line round-trips and is not readable as JSON`() {
        val line = crypto.sealLine("""{"ts":1,"text":"secret words"}""")
        assertTrue(line.startsWith("v1:"))
        assertFalse(line.contains("secret"))
        assertFalse(line.contains('\n'))
        assertEquals("""{"ts":1,"text":"secret words"}""", crypto.openLine(line))
        // 12-byte IV + ciphertext + 16-byte tag, base64.
        val body = Base64.getDecoder().decode(line.removePrefix("v1:"))
        assertEquals(12 + """{"ts":1,"text":"secret words"}""".length + 16, body.size)
    }

    @Test fun `each line has its own IV`() {
        assertNotEquals(crypto.sealLine("same"), crypto.sealLine("same"))
    }

    @Test fun `a changed byte fails to open`() {
        val line = crypto.sealLine("""{"ts":1,"text":"hello"}""")
        val bytes = Base64.getDecoder().decode(line.removePrefix("v1:"))
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
        val tampered = "v1:" + Base64.getEncoder().encodeToString(bytes)
        try {
            crypto.openLine(tampered)
            fail("a tampered line must not open")
        } catch (_: LocalDataCrypto.Unreadable) {
        }
    }

    @Test fun `a line does not open under another key or a truncated or non-base64 body`() {
        val line = crypto.sealLine("""{"ts":1}""")
        val other = LocalDataCrypto(LocalDataCrypto.newKey())
        for (bad in listOf(line.dropLast(8), "v1:%%%not base64%%%", "v1:", "{\"ts\":1}")) {
            try {
                other.openLine(bad)
                fail("opened: $bad")
            } catch (_: LocalDataCrypto.Unreadable) {
            }
        }
        try {
            other.openLine(line)
            fail("opened under another key")
        } catch (_: LocalDataCrypto.Unreadable) {
        }
    }

    @Test fun `the context is bound in, so a history line is not a recording and the reverse`() {
        val plain = "payload".toByteArray()
        val sealed = crypto.seal(plain, LocalDataCrypto.recordingAad("a"))
        assertArrayEquals(plain, crypto.open(sealed, LocalDataCrypto.recordingAad("a")))
        for (aad in listOf(LocalDataCrypto.recordingAad("b"), "verbatide-history-v1".toByteArray())) {
            try {
                crypto.open(sealed, aad)
                fail("opened under the wrong context")
            } catch (_: LocalDataCrypto.Unreadable) {
            }
        }
        val asLine = "v1:" + Base64.getEncoder().encodeToString(sealed)
        try {
            crypto.openLine(asLine)
            fail("a recording must not open as a history line")
        } catch (_: LocalDataCrypto.Unreadable) {
        }
    }

    // ---------- recordings ----------

    @Test fun `a recording streams out sealed and reads back`() {
        val dir = Files.createTempDirectory("rec-test").toFile()
        val pcm = ByteArray(32_000) { (it * 7).toByte() }
        val file = File(dir, "id1.wav.enc")
        file.outputStream().buffered().use { raw ->
            val out = crypto.sealingStream(raw, "id1")
            WavWriter.writeTo(out, pcm)
            out.close()
        }
        val onDisk = file.readBytes()
        assertEquals("iv + wav + tag", 12 + 44 + pcm.size + 16, onDisk.size)
        assertFalse("no RIFF in the clear", String(onDisk, Charsets.ISO_8859_1).contains("RIFF"))
        assertArrayEquals(WavWriter.encode(pcm), crypto.openRecording(file, "id1"))
        assertNull("another entry's id does not open it", crypto.openRecording(file, "id2"))
        onDisk[onDisk.size - 20] = (onDisk[onDisk.size - 20].toInt() xor 1).toByte()
        file.writeBytes(onDisk)
        assertNull("a changed byte opens nothing, not a partial result", crypto.openRecording(file, "id1"))
        assertNull(crypto.openRecording(File(dir, "missing.wav.enc"), "missing"))
        dir.deleteRecursively()
    }

    // ---------- the history file ----------

    @Test fun `a sealed store writes only sealed lines and reads them back`() {
        val file = tempFile()
        val s = store(file)
        for (i in 1..3) s.append(entry(ts(i), "dictation $i"), now = ts(10), maxBytes = 0, maxDays = 0)
        val lines = file.readLines().filter { it.isNotBlank() }
        assertEquals(3, lines.size)
        assertTrue(lines.all { it.startsWith("v1:") })
        assertFalse(file.readText().contains("dictation"))
        assertEquals(listOf("dictation 3", "dictation 2", "dictation 1"), s.load().map { it.text })
        assertEquals(3, s.count())
        assertEquals("dictation 3", s.latest()?.text)
        assertEquals(listOf("dictation 2"), s.search(10) { it.text.contains("2") }.entries.map { it.text })
        file.parentFile.deleteRecursively()
    }

    @Test fun `plain lines of older versions still parse, and one rewrite converts them`() {
        val file = tempFile()
        val plain = HistoryManager.HistoryStore(file, FakePrefs())
        for (i in 1..3) plain.append(entry(ts(i), "old $i"), now = ts(10), maxBytes = 0, maxDays = 0)
        val sealed = store(file)
        assertEquals("sealed codec reads the plain file", listOf("old 3", "old 2", "old 1"), sealed.load().map { it.text })
        assertTrue(sealed.hasPlainLines())

        // A new dictation lands as a sealed line next to the plain ones.
        sealed.append(entry(ts(4), "new 4"), now = ts(10), maxBytes = 0, maxDays = 0)
        assertEquals(listOf("new 4", "old 3", "old 2", "old 1"), sealed.load().map { it.text })
        assertEquals(4, sealed.count())
        assertEquals("new 4", sealed.latest()?.text)
        assertEquals(listOf("old 2"), sealed.search(10) { it.text == "old 2" }.entries.map { it.text })
        val page = sealed.page(skip = 1, limit = 2)
        assertEquals(listOf("old 3", "old 2"), page.entries.map { it.text })
        assertTrue(page.hasMore)

        assertTrue(sealed.rewriteAll())
        assertFalse(sealed.hasPlainLines())
        assertTrue(file.readLines().filter { it.isNotBlank() }.all { it.startsWith("v1:") })
        assertFalse(file.readText().contains("old "))
        assertEquals(listOf("new 4", "old 3", "old 2", "old 1"), sealed.load().map { it.text })
        assertEquals("the temp file is gone", false, File(file.parentFile, file.name + ".tmp").exists())
        file.parentFile.deleteRecursively()
    }

    @Test fun `the pre-JSON-Lines array is converted to sealed lines too`() {
        val file = tempFile()
        file.writeText("""[{"ts":${ts(1)},"text":"from the array","provider":"p"}]""")
        val s = store(file)
        assertTrue(s.hasPlainLines())
        assertTrue(s.rewriteAll())
        assertTrue(file.readText().startsWith("v1:"))
        assertEquals(listOf("from the array"), s.load().map { it.text })
        file.parentFile.deleteRecursively()
    }

    @Test fun `remove, replace, merge and retention work on sealed lines`() {
        val file = tempFile()
        val s = store(file)
        for (i in 1..4) s.append(entry(ts(i), "e$i"), now = ts(10), maxBytes = 0, maxDays = 0)
        assertEquals(listOf("e2"), s.removeByTs(ts(2))!!.map { it.text })
        assertTrue(s.replace(ts(3), entry(ts(3), "e3 edited")))
        assertEquals(1, s.merge(listOf(entry(ts(2), "e2 back"), entry(ts(4), "dup")), now = ts(10), maxBytes = 0, maxDays = 0))
        assertEquals(listOf("e4", "e3 edited", "e2 back", "e1"), s.load().map { it.text })
        assertTrue(file.readLines().filter { it.isNotBlank() }.all { it.startsWith("v1:") })

        // Size retention counts the bytes the sealed lines really take.
        val oneLine = file.readLines().first { it.isNotBlank() }.length + 1L
        s.append(entry(ts(5), "e5"), now = ts(10), maxBytes = oneLine * 3, maxDays = 0)
        assertTrue(file.length() <= oneLine * 3)
        assertEquals("e5", s.latest()?.text)
        // Age retention.
        s.tidyIfDue(now = ts(5) + 100L * 24 * 3600_000, maxBytes = 0, maxDays = 90)
        assertEquals(0, s.count())
        file.parentFile.deleteRecursively()
    }

    @Test fun `a damaged sealed line among readable ones goes to the sidecar, the rest stays`() {
        val file = tempFile()
        val s = store(file)
        for (i in 1..3) s.append(entry(ts(i), "e$i"), now = ts(10), maxBytes = 0, maxDays = 0)
        val lines = file.readLines().toMutableList()
        lines[1] = lines[1].dropLast(12) // a write cut off
        file.writeText(lines.joinToString("\n", postfix = "\n"))
        assertEquals(listOf("e3", "e1"), s.load().map { it.text })
        assertTrue(File(file.parentFile, file.name + ".corrupt").readText().contains(lines[1]))
        assertEquals(2, file.readLines().count { it.isNotBlank() })
        file.parentFile.deleteRecursively()
    }

    @Test fun `with another key nothing opens, and nothing is moved, rewritten or called corrupt`() {
        val file = tempFile()
        store(file).apply { for (i in 1..3) append(entry(ts(i), "e$i"), now = ts(10), maxBytes = 0, maxDays = 0) }
        val before = file.readBytes()
        val wrongKey = store(file, HistoryCodec.Sealed(LocalDataCrypto(LocalDataCrypto.newKey())))
        assertNull("an unreadable file is reported, not an empty history", wrongKey.loadOrNull())
        assertEquals(emptyList<HistoryEntry>(), wrongKey.page(0, 10).entries)
        assertNull(wrongKey.removeByTs(ts(1)))
        assertFalse(wrongKey.replace(ts(1), entry(ts(1), "x")))
        assertNull(wrongKey.merge(listOf(entry(ts(9), "y"))))
        assertEquals(3, wrongKey.count())
        assertArrayEquals("the file is byte for byte what it was", before, file.readBytes())
        assertFalse(File(file.parentFile, file.name + ".corrupt").exists())
        file.parentFile.deleteRecursively()
    }

    @Test fun `a locked store reads plain lines, leaves sealed ones alone and writes nothing`() {
        val file = tempFile()
        store(file).append(entry(ts(1), "sealed"), now = ts(10), maxBytes = 0, maxDays = 0)
        file.appendText("""{"ts":${ts(2)},"text":"plain","provider":"p"}""" + "\n")
        val before = file.readBytes()
        val locked = store(file, HistoryCodec.Locked)
        assertEquals(listOf("plain"), locked.page(0, 10).entries.map { it.text })
        assertNull("no append next to sealed data", locked.append(entry(ts(3), "new")))
        assertNull(locked.loadOrNull())
        assertArrayEquals(before, file.readBytes())
        file.parentFile.deleteRecursively()
    }

    @Test fun `the first and last lines tell whether sealed data is there`() {
        val file = tempFile()
        assertFalse(HistoryManager.hasSealedLines(file))
        store(file).append(entry(ts(1), "a"), now = ts(10), maxBytes = 0, maxDays = 0)
        assertTrue(HistoryManager.hasSealedLines(file))
        file.writeText("""{"ts":1,"text":"plain","provider":"p"}""" + "\n")
        assertFalse(HistoryManager.hasSealedLines(file))
        file.parentFile.deleteRecursively()
    }

    @Test fun `diskBytes is the real line length`() {
        for (n in listOf(0, 1, 2, 3, 100, 1001)) {
            val json = "x".repeat(n)
            assertEquals(crypto.sealLine(json).length + 1L, HistoryCodec.Sealed(crypto).diskBytes(n))
        }
    }

    @Test fun `the streaming sink output equals the buffered one`() {
        val out = ByteArrayOutputStream()
        val sealing = crypto.sealingStream(out, "z")
        sealing.write(byteArrayOf(1, 2, 3))
        sealing.close()
        assertArrayEquals(byteArrayOf(1, 2, 3), crypto.open(out.toByteArray(), LocalDataCrypto.recordingAad("z")))
    }
}

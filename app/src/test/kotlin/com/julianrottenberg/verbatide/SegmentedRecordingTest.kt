package com.julianrottenberg.verbatide

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Random

/** The segmented layout of a sealed recording ([RecordingFormat]): round trips, tampering, random access, bounded memory. */
class SegmentedRecordingTest {
    private val key = LocalDataCrypto.newKey()
    private val crypto = LocalDataCrypto(key)
    private val seg = RecordingFormat.SEGMENT
    private val sealedSeg = RecordingFormat.SEALED_SEGMENT
    private val header = RecordingFormat.HEADER_BYTES
    private val dir: File = Files.createTempDirectory("segmented-test").toFile()

    private fun plain(n: Int) = ByteArray(n) { (it * 31 + it / 7).toByte() }

    /** The sealed bytes of [data], written in awkward pieces. */
    private fun sealed(
        data: ByteArray,
        id: String = "r1",
        pieces: Int = 4096 + 13,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        crypto.sealingStream(out, id).use { s ->
            var at = 0
            while (at < data.size) {
                val n = minOf(pieces, data.size - at)
                s.write(data, at, n)
                at += n
            }
        }
        return out.toByteArray()
    }

    private fun fileOf(bytes: ByteArray): File = File(dir, "f${System.nanoTime()}.wav.enc").also { it.writeBytes(bytes) }

    private fun open(
        bytes: ByteArray,
        id: String = "r1",
    ): ByteArray? = crypto.openRecording(fileOf(bytes), id)

    @Test fun `round trip at the segment edges`() {
        for (n in listOf(0, 1, seg - 1, seg, seg + 1, 2 * seg, 1_000_000)) {
            val data = plain(n)
            val bytes = sealed(data)
            val segments = if (n == 0) 1 else (n + seg - 1) / seg
            assertEquals("file size for $n", header + n + 16 * segments, bytes.size)
            assertArrayEquals("round trip for $n", data, open(bytes))
            assertEquals(n.toLong(), RecordingFormat.plaintextSize(bytes.size.toLong()))
        }
    }

    @Test fun `the file starts with the magic and version and is not readable`() {
        val bytes = sealed(WavWriter.encode(plain(5000)))
        assertArrayEquals(RecordingFormat.MAGIC, bytes.copyOfRange(0, 5))
        assertEquals(2, bytes[4].toInt())
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("RIFF"))
    }

    @Test fun `the size of the writes does not change the file`() {
        val data = plain(3 * seg + 100)
        for (pieces in listOf(1, 7, seg - 1, seg, seg + 1, data.size)) {
            assertArrayEquals(data, open(sealed(data, pieces = pieces)))
        }
    }

    @Test fun `each file has its own nonce prefix`() {
        assertFalse(sealed(plain(10)).copyOfRange(5, 12).contentEquals(sealed(plain(10)).copyOfRange(5, 12)))
    }

    // ---------- opening fails, never a partial result ----------

    private val data = plain(3 * seg + 10)
    private val good get() = sealed(data)

    private fun segmentRange(index: Int): IntRange = header + index * sealedSeg until minOf(good.size, header + (index + 1) * sealedSeg)

    @Test fun `a dropped final segment fails`() {
        val bytes = good
        val cut = bytes.copyOfRange(0, header + 3 * sealedSeg)
        assertNull(open(cut))
        assertNull("also at open, before any playback", crypto.openSource(fileOf(cut), "r1"))
    }

    @Test fun `a dropped middle segment fails`() {
        val bytes = good
        val dropped = bytes.copyOfRange(0, header + sealedSeg) + bytes.copyOfRange(header + 2 * sealedSeg, bytes.size)
        assertNull(open(dropped))
    }

    @Test fun `two swapped segments fail`() {
        val bytes = good
        val swapped = bytes.copyOf()
        System.arraycopy(bytes, header + sealedSeg, swapped, header, sealedSeg)
        System.arraycopy(bytes, header, swapped, header + sealedSeg, sealedSeg)
        assertNull(open(swapped))
    }

    @Test fun `a flipped byte fails wherever it is`() {
        val bytes = good
        for (at in listOf(7, header + 5, header + sealedSeg + 100, bytes.size - 20, bytes.size - 1)) {
            val flipped = bytes.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            assertNull("byte $at", open(flipped))
        }
    }

    @Test fun `the wrong id, another key and another file's segments fail`() {
        val bytes = good
        assertNull(open(bytes, id = "r2"))
        assertNull(LocalDataCrypto(LocalDataCrypto.newKey()).openRecording(fileOf(bytes), "r1"))
        // The same plaintext sealed again has other nonces: segments cannot be mixed between files.
        val other = sealed(data)
        val mixed = bytes.copyOf()
        System.arraycopy(other, header, mixed, header, sealedSeg)
        assertNull(open(mixed))
    }

    @Test fun `a file cut in the middle of a segment fails`() {
        val bytes = good
        for (cut in listOf(bytes.size - 1, header + sealedSeg + 5000, header + 10, header + 16, header, 3, 0)) {
            assertNull("cut at $cut", open(bytes.copyOf(cut)))
        }
        assertNull("a wrong magic", open(bytes.copyOf().also { it[0] = 'X'.code.toByte() }))
        assertNull("a missing file", crypto.openRecording(File(dir, "missing.wav.enc"), "r1"))
    }

    // ---------- random access ----------

    @Test fun `random reads match the plaintext, across segment boundaries`() {
        val big = plain(3 * seg + 4321)
        crypto.openSource(fileOf(sealed(big)), "r1")!!.use { src ->
            assertEquals(big.size.toLong(), src.size)
            val rnd = Random(7)
            val cases =
                listOf(0L to 10, seg - 5L to 10, seg.toLong() to seg, 2L * seg - 1 to 3, 0L to big.size, big.size - 3L to 10, 1L to 2 * seg + 3) +
                    List(60) { rnd.nextInt(big.size).toLong() to 1 + rnd.nextInt(3 * seg) }
            for ((position, length) in cases) {
                val target = ByteArray(length + 4)
                val n = src.readAt(position, target, 2, length)
                val expected = minOf(length.toLong(), big.size - position).toInt()
                assertEquals("count at $position+$length", expected, n)
                assertArrayEquals(
                    "bytes at $position+$length",
                    big.copyOfRange(position.toInt(), position.toInt() + expected),
                    target.copyOfRange(2, 2 + expected),
                )
                assertEquals("bytes around the read stay untouched", 0, target[0].toInt() + target[1].toInt() + target[length + 2] + target[length + 3])
            }
            assertEquals(-1, src.readAt(big.size.toLong(), ByteArray(4), 0, 4))
            assertEquals(-1, src.readAt(big.size + 100L, ByteArray(4), 0, 4))
            assertArrayEquals(big, (src as SealedRecording).readAll())
        }
    }

    @Test fun `an empty recording opens and reads nothing`() {
        crypto.openSource(fileOf(sealed(ByteArray(0))), "r1")!!.use { src ->
            assertEquals(0L, src.size)
            assertEquals(-1, src.readAt(0, ByteArray(4), 0, 4))
        }
    }

    @Test fun `a segment changed after opening fails the read that touches it`() {
        val bytes = good
        val file = fileOf(bytes)
        crypto.openSource(file, "r1")!!.use { src ->
            val flipped = bytes.copyOf().also { it[header + 100] = (it[header + 100].toInt() xor 1).toByte() }
            file.writeBytes(flipped)
            assertEquals("a segment that was not touched is fine", 4, src.readAt(2L * seg, ByteArray(4), 0, 4))
            try {
                src.readAt(0, ByteArray(4), 0, 4)
                fail("a changed segment must not be read")
            } catch (_: IOException) {
            }
        }
    }

    @Test fun `a legacy plain recording reads at random too`() {
        val wav = WavWriter.encode(plain(1000))
        val file = File(dir, "old.wav").also { it.writeBytes(wav) }
        PlainRecording(file).use { src ->
            assertEquals(wav.size.toLong(), src.size)
            val t = ByteArray(10)
            assertEquals(10, src.readAt(100, t, 0, 10))
            assertArrayEquals(wav.copyOfRange(100, 110), t)
            assertEquals(-1, src.readAt(wav.size.toLong(), t, 0, 10))
        }
    }

    // ---------- the writer holds one segment ----------

    private class Watching : ByteArrayOutputStream() {
        var closed = false

        override fun close() {
            closed = true
        }
    }

    @Test fun `the writer passes each full segment on and holds one at most`() {
        val out = Watching()
        val s = crypto.sealingStream(out, "r1")
        assertEquals("only the header so far", header, out.size())

        s.write(plain(seg))
        assertEquals("a full segment waits: it may be the final one", header, out.size())

        s.write(byteArrayOf(1))
        assertEquals("the first segment went out when more arrived", header + sealedSeg, out.size())

        s.write(plain(2 * seg))
        assertEquals("three full segments' worth written, two sealed", header + 3 * sealedSeg, out.size())

        // Many small writes never grow what is held beyond a segment: output keeps pace.
        val before = out.size()
        repeat(seg) { s.write(7) }
        assertTrue(out.size() > before)
        assertFalse(out.closed)
        s.close()
        assertTrue(out.closed)
        assertNotNull(RecordingFormat.plaintextSize(out.size().toLong()))
        assertEquals((1 + seg + 2 * seg + seg).toLong(), RecordingFormat.plaintextSize(out.size().toLong()))
        // Closing twice is harmless.
        s.close()
    }

    @Test fun `a stream that was never closed is not a recording`() {
        val out = Watching()
        val s = crypto.sealingStream(out, "r1")
        s.write(plain(2 * seg + 5))
        assertNull(open(out.toByteArray()))
    }
}

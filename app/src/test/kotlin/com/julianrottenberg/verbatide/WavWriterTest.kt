package com.julianrottenberg.verbatide

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test

class WavWriterTest {

    @Test fun `empty pcm produces 44-byte header`() {
        val wav = WavWriter.encode(ByteArray(0))
        assertEquals(44, wav.size)
    }

    @Test fun `starts with RIFF`() {
        val wav = WavWriter.encode(ByteArray(0))
        assertEquals("RIFF", String(wav.copyOfRange(0, 4)))
    }

    @Test fun `contains WAVE format`() {
        val wav = WavWriter.encode(ByteArray(0))
        assertEquals("WAVE", String(wav.copyOfRange(8, 12)))
    }

    @Test fun `file size field correct`() {
        val wav = WavWriter.encode(ByteArray(100))
        assertEquals(36 + 100, readInt(wav, 4))
    }

    @Test fun `data size field correct`() {
        val wav = WavWriter.encode(ByteArray(100))
        assertEquals(100, readInt(wav, 40))
    }

    @Test fun `sample rate 16kHz`() {
        val wav = WavWriter.encode(ByteArray(0), sampleRate = 16000)
        assertEquals(16000, readInt(wav, 24))
    }

    @Test fun `byte rate correct for 16kHz mono 16-bit`() {
        val wav = WavWriter.encode(ByteArray(0), sampleRate = 16000)
        assertEquals(32000, readInt(wav, 28)) // 16000 * 1 * 2
    }

    @Test fun `pcm data appended after header`() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val wav = WavWriter.encode(pcm)
        assertEquals(48, wav.size)
        assertArrayEquals(pcm, wav.copyOfRange(44, 48))
    }

    // ---------- streaming: the same bytes as the joined WAV ----------

    private fun pcm(n: Int) = ByteArray(n) { (it * 31 + it / 7).toByte() }

    private fun bytesOf(body: okhttp3.RequestBody): ByteArray = okio.Buffer().also { body.writeTo(it) }.readByteArray()

    @Test fun `the header alone is the old header`() {
        for (n in listOf(0, 1, 100, 32_000)) {
            assertArrayEquals(WavWriter.encode(pcm(n)).copyOfRange(0, 44), WavWriter.header(n))
        }
    }

    @Test fun `writeTo writes exactly the encoded WAV`() {
        for (n in listOf(0, 1, 3200, 1_000_001)) {
            val out = java.io.ByteArrayOutputStream()
            WavWriter.writeTo(out, pcm(n))
            assertArrayEquals(WavWriter.encode(pcm(n)), out.toByteArray())
        }
    }

    @Test fun `the upload body has the bytes and the length of the joined WAV`() {
        val type = "audio/wav".toMediaType()
        for (n in listOf(0, 1, 3200, 1_000_001)) {
            val pcm = pcm(n)
            val old = WavWriter.encode(pcm).toRequestBody(type)
            val streaming = WavAudio.fromPcm(pcm).requestBody(type)
            assertEquals(old.contentLength(), streaming.contentLength())
            assertEquals(type, streaming.contentType())
            assertArrayEquals(bytesOf(old), bytesOf(streaming))
            // OkHttp may write a body again (a retry or a redirect).
            assertArrayEquals(bytesOf(old), bytesOf(streaming))
        }
    }

    @Test fun `a kept recording's bytes upload as they are`() {
        val wav = WavWriter.encode(pcm(5000))
        val audio = WavAudio.fromWav(wav)
        assertEquals(wav.size, audio.size)
        assertArrayEquals(wav, bytesOf(audio.requestBody("audio/wav".toMediaType())))
        assertArrayEquals(wav, audio.toByteArray())
        val tiny = WavAudio.fromWav(ByteArray(10) { it.toByte() })
        assertEquals(10, tiny.size)
        assertArrayEquals(ByteArray(10) { it.toByte() }, tiny.toByteArray())
    }

    private fun readInt(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
        ((buf[off + 1].toInt() and 0xFF) shl 8) or
        ((buf[off + 2].toInt() and 0xFF) shl 16) or
        ((buf[off + 3].toInt() and 0xFF) shl 24)
}

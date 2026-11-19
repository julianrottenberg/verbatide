package com.julianrottenberg.verbatide

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.OutputStream

/** Wraps raw PCM bytes in a WAV container. */
object WavWriter {
    /** The 44-byte header of a WAV that holds [dataSize] bytes of PCM. */
    fun header(
        dataSize: Int,
        sampleRate: Int = 16000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val header = ByteArray(44)

        fun putStr(off: Int, s: String) = s.forEachIndexed { i, c -> header[off + i] = c.code.toByte() }
        fun putInt(off: Int, v: Int) { for (i in 0..3) header[off + i] = (v shr (8 * i) and 0xFF).toByte() }
        fun putShort(off: Int, v: Int) { header[off] = (v and 0xFF).toByte(); header[off + 1] = (v shr 8 and 0xFF).toByte() }

        putStr(0, "RIFF")
        putInt(4, 36 + dataSize)
        putStr(8, "WAVE")
        putStr(12, "fmt ")
        putInt(16, 16)            // fmt chunk size
        putShort(20, 1)           // PCM format
        putShort(22, channels)
        putInt(24, sampleRate)
        putInt(28, byteRate)
        putShort(32, blockAlign)
        putShort(34, bitsPerSample)
        putStr(36, "data")
        putInt(40, dataSize)
        return header
    }

    /** A whole WAV in one array. Production code streams instead ([writeTo], [WavAudio]); this is the reference the tests compare against. */
    fun encode(pcm: ByteArray, sampleRate: Int = 16000, channels: Int = 1, bitsPerSample: Int = 16): ByteArray =
        header(pcm.size, sampleRate, channels, bitsPerSample) + pcm

    /** Writes the WAV of [pcm] to [out]: the header, then the PCM, with no joined copy. */
    fun writeTo(out: OutputStream, pcm: ByteArray, sampleRate: Int = 16000, channels: Int = 1, bitsPerSample: Int = 16) {
        out.write(header(pcm.size, sampleRate, channels, bitsPerSample))
        writeInChunks(out, pcm, 0, pcm.size)
    }

    private const val CHUNK = 64 * 1024

    /**
     * Writes in pieces: a cipher stream answers every write with an array as
     * long as the write, so one 25 MB write would allocate another 25 MB.
     */
    internal fun writeInChunks(out: OutputStream, data: ByteArray, offset: Int, length: Int) {
        var at = offset
        val end = offset + length
        while (at < end) {
            val n = minOf(CHUNK, end - at)
            out.write(data, at, n)
            at += n
        }
    }
}

/**
 * Audio for an upload: a WAV header and the bytes behind it, held apart.
 * Joining them was a 25 MB copy on top of the 25 MB of PCM; here the body
 * writes the header and then the PCM straight into the connection, and the
 * bytes on the wire (and the Content-Length) are those of [WavWriter.encode].
 */
class WavAudio private constructor(
    private val header: ByteArray,
    private val data: ByteArray,
    private val offset: Int,
    private val length: Int,
) {
    /** Bytes of the whole WAV file. */
    val size: Int get() = header.size + length

    /** The whole WAV as one array: for tests and small payloads only. */
    fun toByteArray(): ByteArray = header + data.copyOfRange(offset, offset + length)

    fun writeTo(out: OutputStream) {
        out.write(header)
        WavWriter.writeInChunks(out, data, offset, length)
    }

    /** A streaming body of known length: nothing is copied before the sink takes it. */
    fun requestBody(type: MediaType): RequestBody =
        object : RequestBody() {
            override fun contentType() = type

            override fun contentLength() = size.toLong()

            override fun writeTo(sink: BufferedSink) {
                sink.write(header)
                sink.write(data, offset, length)
            }
        }

    companion object {
        /** [pcm] as a 16 kHz mono 16-bit WAV, without copying it. */
        fun fromPcm(pcm: ByteArray): WavAudio = WavAudio(WavWriter.header(pcm.size), pcm, 0, pcm.size)

        /** An existing WAV file's bytes (a kept recording): the first 44 bytes are the header, no copy of the rest. */
        fun fromWav(wav: ByteArray): WavAudio {
            val headerSize = minOf(44, wav.size)
            return WavAudio(wav.copyOfRange(0, headerSize), wav, headerSize, wav.size - headerSize)
        }
    }
}

package com.julianrottenberg.verbatide.testing

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Just enough RIFF/WAVE parsing for the test assets: 16-bit mono PCM. */
object Wav {
    class Pcm(
        val bytes: ByteArray,
        val sampleRate: Int,
    ) {
        val seconds: Double get() = bytes.size / 2.0 / sampleRate
    }

    fun parse(wav: ByteArray): Pcm {
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        require(String(wav, 0, 4) == "RIFF" && String(wav, 8, 4) == "WAVE") { "not a WAV file" }
        var pos = 12
        var rate = 0
        while (pos + 8 <= wav.size) {
            val id = String(wav, pos, 4)
            val size = b.getInt(pos + 4)
            if (id == "fmt ") {
                require(b.getShort(pos + 8).toInt() == 1) { "not PCM" }
                require(b.getShort(pos + 10).toInt() == 1) { "not mono" }
                rate = b.getInt(pos + 12)
                require(b.getShort(pos + 22).toInt() == 16) { "not 16-bit" }
            } else if (id == "data") {
                val end = minOf(wav.size, pos + 8 + size)
                return Pcm(wav.copyOfRange(pos + 8, end), rate)
            }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk")
    }
}

package com.julianrottenberg.verbatide

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceGateTest {
    private fun pcm(
        seconds: Double,
        amplitude: Int,
    ): ByteArray {
        val n = (AudioCapture.SAMPLE_RATE * seconds).toInt()
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (amplitude * kotlin.math.sin(2 * Math.PI * 300 * i / AudioCapture.SAMPLE_RATE)).toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = (v shr 8).toByte()
        }
        return out
    }

    @Test fun `digital silence and a quiet room are silent`() {
        assertFalse(AudioCapture.hasSound(ByteArray(32_000)))
        // About -67 dBFS: a muted or covered mic's noise floor.
        assertFalse(AudioCapture.hasSound(pcm(2.0, 20)))
    }

    @Test fun `quiet speech counts, even one short burst in a long silence`() {
        // About -41 dBFS: quiet speech; about -53 dBFS: a whisper away from the phone.
        assertTrue(AudioCapture.hasSound(pcm(1.0, 400)))
        assertTrue(AudioCapture.hasSound(pcm(1.0, 100)))
        val burst = ByteArray(32_000 * 3) + pcm(0.2, 400) + ByteArray(32_000 * 3)
        assertTrue(AudioCapture.hasSound(burst))
    }
}

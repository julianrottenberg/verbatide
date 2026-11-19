package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioLevelTest {
    private fun pcm(amplitude: Int, samples: Int = 1600): ByteArray {
        val b = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val v = if (i % 2 == 0) amplitude else -amplitude
            b[i * 2] = (v and 0xFF).toByte()
            b[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return b
    }

    @Test fun `silence is zero and full scale is one`() {
        assertEquals(0f, AudioCapture.level(pcm(0), 3200), 0f)
        assertEquals(1f, AudioCapture.level(pcm(32000), 3200), 0f)
    }

    @Test fun `louder input reads higher`() {
        val quiet = AudioCapture.level(pcm(300), 3200)
        val speech = AudioCapture.level(pcm(3000), 3200)
        assertTrue("$quiet < $speech", quiet < speech)
    }

    @Test fun `an empty buffer is silence`() {
        assertEquals(0f, AudioCapture.level(ByteArray(0), 0), 0f)
    }
}

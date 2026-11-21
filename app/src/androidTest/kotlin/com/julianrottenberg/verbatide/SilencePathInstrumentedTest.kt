package com.julianrottenberg.verbatide

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.testing.FieldsActivity
import com.julianrottenberg.verbatide.testing.FieldsTestBase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.julianrottenberg.verbatide.testing.PipelineHarness
import java.util.concurrent.TimeUnit

/**
 * A dictation of silence inserts nothing and tells the user so.
 *
 * The emulator's microphone cannot be driven, and the service's recorder is
 * private, so this goes through the seam the pipeline already has: the
 * `stopAudio` lambda that hands [DictationPipeline] the recorded PCM. Every
 * other part is the service's own wiring (the pipeline built exactly as
 * [WhisperAccessibilityService] builds it, the real [TextInjector], the real
 * focused field); only the [DictationUi], which would be
 * the bubble's message pill, is a recorder, so the message can be asserted.
 */
@RunWith(AndroidJUnit4::class)
class SilencePathInstrumentedTest : FieldsTestBase() {
    @Test
    fun digitalSilenceInsertsNothingAndSaysSo() {
        focusPlain()
        val oneSecondOfSilence = ByteArray(AudioCapture.SAMPLE_RATE * 2)
        val result = PipelineHarness.dictate(ctx, service(), oneSecondOfSilence)
        assertTrue("the dictation finished", result.done.await(15, TimeUnit.SECONDS))
        assertEquals(ctx.getString(R.string.service_nothing_heard), result.message)
        assertEquals("no text was inserted", FieldsActivity.INITIAL_TEXT, plainText())
    }

    @Test
    fun noiseFloorBelowTheThresholdCountsAsSilence() {
        focusPlain()
        // +-8 of 32768 is about -72 dBFS, the hiss of a quiet microphone.
        val pcm = ByteArray(AudioCapture.SAMPLE_RATE * 2)
        for (i in 0 until pcm.size / 2) {
            val v = if (i % 2 == 0) 8 else -8
            pcm[2 * i] = v.toByte()
            pcm[2 * i + 1] = (v shr 8).toByte()
        }
        val result = PipelineHarness.dictate(ctx, service(), pcm)
        assertTrue(result.done.await(15, TimeUnit.SECONDS))
        assertEquals(ctx.getString(R.string.service_nothing_heard), result.message)
        assertEquals(FieldsActivity.INITIAL_TEXT, plainText())
    }

    @Test
    fun aTapTooShortToHoldAnySpeechSaysNothingWasRecorded() {
        focusPlain()
        val result = PipelineHarness.dictate(ctx, service(), ByteArray(100))
        assertTrue(result.done.await(15, TimeUnit.SECONDS))
        assertNotNull(result.message)
        assertEquals(ctx.getString(R.string.service_nothing_recorded), result.message)
        assertEquals(FieldsActivity.INITIAL_TEXT, plainText())
    }

    @Test
    fun aPasswordFieldDropsTheDictationEvenWithSpeech() {
        focusPassword()
        // Loud audio: only the password rule can stop this one.
        val loud = ByteArray(AudioCapture.SAMPLE_RATE * 2)
        for (i in 0 until loud.size / 2) {
            val v = if (i % 2 == 0) 12000 else -12000
            loud[2 * i] = v.toByte()
            loud[2 * i + 1] = (v shr 8).toByte()
        }
        val result = PipelineHarness.dictate(ctx, service(), loud)
        assertTrue(result.done.await(15, TimeUnit.SECONDS))
        assertEquals(ctx.getString(R.string.service_password_field), result.message)
        assertEquals(FieldsActivity.INITIAL_PASSWORD.length, passwordText().length)
        assertEquals(FieldsActivity.INITIAL_TEXT, plainText())
    }
}

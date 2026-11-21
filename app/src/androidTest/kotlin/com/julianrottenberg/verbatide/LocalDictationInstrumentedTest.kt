package com.julianrottenberg.verbatide

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.julianrottenberg.verbatide.testing.FieldsActivity
import com.julianrottenberg.verbatide.testing.FieldsTestBase
import com.julianrottenberg.verbatide.testing.ModelInstall
import com.julianrottenberg.verbatide.testing.PipelineHarness
import com.julianrottenberg.verbatide.testing.Wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The whole path after the recorder stops, with a real model: speech goes in
 * through the pipeline's `stopAudio` seam, the on-device engine transcribes it,
 * and the text lands in the focused field, after the text that
 * was already there. The field and the insertion are the production ones; the
 * dictation adds one entry to the app's history, as any dictation does.
 */
@RunWith(AndroidJUnit4::class)
class LocalDictationInstrumentedTest : FieldsTestBase() {
    @Test
    fun speechIsTranscribedOnTheDeviceAndInsertedAtTheCaret() {
        val model = MODEL_CATALOG.first { it.archive == "sherpa-onnx-moonshine-tiny-en-int8" }
        ModelInstall.ensure(ctx, model)
        val pcm =
            Wav.parse(
                InstrumentationRegistry.getInstrumentation().context.assets.open("speech_sample.wav").use { it.readBytes() },
            )
        focusPlain()
        setCaret(FieldsActivity.INITIAL_TEXT.length)
        try {
            LocalEngine.reload(ctx)
            val result = PipelineHarness.dictate(ctx, service(), pcm.bytes)
            assertTrue("the dictation finished", result.done.await(60, TimeUnit.SECONDS))
            val text = plainText()
            val words = LocalTranscriptionInstrumentedTest.normalise(text)
            assertTrue("the field should hold the transcript, got '$text' (message: ${result.message})", "yellow" in words && "lamps" in words)
            assertTrue("the original text stays in front, with a space before the dictation: '$text'", text.startsWith("Hello world "))
            assertEquals("the app confirms the insertion", ctx.getString(R.string.service_inserted), result.message)
        } finally {
            LocalEngine.release()
        }
    }
}

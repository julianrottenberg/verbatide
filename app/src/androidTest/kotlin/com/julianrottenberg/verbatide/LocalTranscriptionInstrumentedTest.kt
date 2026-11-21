package com.julianrottenberg.verbatide

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.julianrottenberg.verbatide.testing.ModelInstall
import com.julianrottenberg.verbatide.testing.Wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Transcription with the real sherpa-onnx model on the device, and the timings
 * and memory that go into docs/performance.md.
 *
 * The model is installed once by the app's own [ModelDownloader] (checksum and
 * size verified, extracted the way the app does it) into the app's files
 * directory and stays there between runs, so the first run needs the network
 * (about 100 MB per model) and later runs do not. The speech is
 * `assets/speech_sample.wav`, a LibriSpeech test-clean utterance:
 *
 *   "After early nightfall the yellow lamps would light up here and there
 *    the squalid quarter of the brothels."
 *
 * The audio is LibriVox's public-domain recording of James Joyce's *A Portrait
 * of the Artist as a Young Man* (text in the public domain); the corpus
 * packaging, LibriSpeech (Panayotov, Chen, Povey, Khudanpur, 2015), is CC BY 4.0.
 * 16 kHz, mono, 16-bit, 6.6 s, 212 kB. It is the `test_wavs/0.wav` that ships in
 * the sherpa-onnx model archives.
 *
 * Timings are sent to the instrumentation as status keys (`perf.<archive>.*`) and
 * logged under the tag `VerbatidePerf`, for scripts/measure-performance.sh.
 */
@RunWith(Parameterized::class)
class LocalTranscriptionInstrumentedTest(
    archive: String,
) {
    private val model: Model = MODEL_CATALOG.first { it.archive == archive }
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    companion object {
        private const val TAG = "VerbatidePerf"
        private const val REFERENCE = "after early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels"
        private const val DECODES = 10
        private const val LOADS = 5

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun models(): List<String> = listOf("sherpa-onnx-moonshine-tiny-en-int8", "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8")

        fun normalise(text: String): List<String> =
            text.lowercase().replace(Regex("[^a-z' ]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }

        /** Word error rate: word-level edit distance over the reference length. */
        fun wer(
            reference: List<String>,
            hypothesis: List<String>,
        ): Double {
            val d = Array(reference.size + 1) { IntArray(hypothesis.size + 1) }
            for (i in 0..reference.size) d[i][0] = i
            for (j in 0..hypothesis.size) d[0][j] = j
            for (i in 1..reference.size) {
                for (j in 1..hypothesis.size) {
                    val cost = if (reference[i - 1] == hypothesis[j - 1]) 0 else 1
                    d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
                }
            }
            return d[reference.size][hypothesis.size].toDouble() / reference.size
        }

        fun report(
            key: String,
            value: String,
        ) {
            Log.i(TAG, "$key=$value")
            InstrumentationRegistry.getInstrumentation().sendStatus(
                0,
                Bundle().apply { putString("perf.$key", value) },
            )
        }

        fun pssKb(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
    }

    private fun speech(): Wav.Pcm {
        val wav = InstrumentationRegistry.getInstrumentation().context.assets.open("speech_sample.wav").use { it.readBytes() }
        return Wav.parse(wav).also {
            assertEquals("the app records at 16 kHz", AudioCapture.SAMPLE_RATE, it.sampleRate)
            assertTrue(it.seconds in 6.0..7.0)
        }
    }

    @Test
    fun transcribesKnownSpeech() {
        ModelInstall.ensure(ctx, model)
        val pcm = speech()

        val pssBefore = pssKb()
        // Loads are repeated: the first reads the model files from disk, the
        // rest from the page cache, which is what a service restart sees.
        val loads = ArrayList<Double>()
        repeat(LOADS - 1) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val t = LocalTranscriber.create(ctx, model.archive)
            loads += (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
            assertNotNull("the model must load on this device (ABI ${android.os.Build.SUPPORTED_ABIS.first()})", t)
            t!!.release()
        }
        val loadStart = SystemClock.elapsedRealtimeNanos()
        val transcriber = LocalTranscriber.create(ctx, model.archive)
        loads += (SystemClock.elapsedRealtimeNanos() - loadStart) / 1e6
        assertNotNull("the model must load on this device (ABI ${android.os.Build.SUPPORTED_ABIS.first()})", transcriber)
        val pssLoaded = pssKb()

        // PSS is sampled while decoding; a decode is too short for dumpsys.
        val peak = AtomicInteger(pssLoaded)
        val sampling = AtomicBoolean(true)
        val sampler =
            Thread {
                while (sampling.get()) {
                    peak.accumulateAndGet(pssKb(), ::maxOf)
                    SystemClock.sleep(20)
                }
            }.also { it.start() }

        val times = ArrayList<Double>()
        var text = ""
        try {
            repeat(DECODES) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                text = transcriber!!.transcribePcm(pcm.bytes, pcm.sampleRate)
                times += (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
            }
        } finally {
            sampling.set(false)
            sampler.join()
            transcriber!!.release()
        }

        val words = normalise(text)
        val error = wer(normalise(REFERENCE), words)
        val sorted = times.sorted()
        val medianMs = sorted[sorted.size / 2]
        val prefix = model.archive
        report("$prefix.transcript", text)
        report("$prefix.wer", "%.3f".format(error))
        report("$prefix.audio_s", "%.2f".format(pcm.seconds))
        val sortedLoads = loads.sorted()
        report("$prefix.load_first_ms", "%.0f".format(loads.first()))
        report("$prefix.load_median_ms", "%.0f".format(sortedLoads[sortedLoads.size / 2]))
        report("$prefix.load_runs", loads.size.toString())
        report("$prefix.first_decode_ms", "%.0f".format(times.first()))
        report("$prefix.decode_median_ms", "%.0f".format(medianMs))
        report("$prefix.decode_runs", DECODES.toString())
        report("$prefix.rtf_median", "%.3f".format(medianMs / 1000.0 / pcm.seconds))
        report("$prefix.rtf_first", "%.3f".format(times.first() / 1000.0 / pcm.seconds))
        report("$prefix.pss_before_load_kb", pssBefore.toString())
        report("$prefix.pss_loaded_kb", pssLoaded.toString())
        report("$prefix.pss_peak_decode_kb", peak.get().toString())

        assertTrue("transcript '$text' should mention the yellow lamps", "yellow" in words && "lamps" in words)
        assertTrue("transcript '$text' should contain 'nightfall'", "nightfall" in words)
        assertTrue("word error rate $error is too high for '$text'", error <= 0.25)
    }
}

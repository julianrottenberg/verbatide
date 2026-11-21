package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.BenchmarkRunner
import com.julianrottenberg.verbatide.BenchmarkRunner.Sample
import com.julianrottenberg.verbatide.DictEntry
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.PostProcessor
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.ProviderHealth
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.TranscriberClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The benchmark replays the user's audio against every keyed provider. Both HTTP
 * clients are replaced by an interceptor that answers per host, so nothing leaves
 * the JVM.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class BenchmarkRunFlowTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(ctx)

    private lateinit var originalStt: OkHttpClient
    private lateinit var originalChat: OkHttpClient
    private val requests = CopyOnWriteArrayList<Request>()

    /** Answer per "host" + stage ("stt" for transcription, "chat" for cleanup); anything else is a 404. */
    private val answers = mutableMapOf<String, Pair<Int, String>>()

    @Before
    fun setUp() {
        originalStt = TranscriberClient.client
        originalChat = PostProcessor.client
        SecurePrefs.allowPlaintext(ctx)
        val stub =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val stage = if (request.url.encodedPath.contains("chat/completions")) "chat" else "stt"
                    val (code, body) = answers[request.url.host + "|" + stage] ?: (404 to "{}")
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code == 200) "OK" else "Error")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
        TranscriberClient.client = stub
        PostProcessor.client = stub
    }

    @After
    fun tearDown() {
        TranscriberClient.client = originalStt
        PostProcessor.client = originalChat
    }

    private fun wav(pcmBytes: Int = 64_000): ByteArray = ByteArray(44 + pcmBytes)

    private fun stt(vararg providers: Provider) {
        providers.forEach { SecurePrefs.putSttApiKey(ctx, "stt-${it.name.lowercase()}", it) }
    }

    private fun chat(vararg providers: Provider) {
        providers.forEach { SecurePrefs.putChatApiKey(ctx, "chat-${it.name.lowercase()}", it) }
    }

    private fun transcript(t: String) = 200 to """{"text":"$t"}"""

    private fun completion(t: String) = 200 to """{"choices":[{"message":{"content":"$t"}}]}"""

    private fun run(
        rawText: String = "",
        audio: ByteArray = wav(),
        progress: MutableList<String> = mutableListOf(),
        cancelled: () -> Boolean = { false },
    ) = BenchmarkRunner.run(ctx, audio, rawText, { progress += it }, cancelled)

    private fun hosts() = requests.map { it.url.host }

    // ---- the transcription stage ----------------------------------------------------------------

    @Test fun `every keyed chain provider is timed, in chain order, with the audio length and model recorded`() {
        stt(Provider.GROQ, Provider.OPENAI)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.OPENAI, Provider.GROQ))
        answers["api.openai.com|stt"] = transcript("one")
        answers["api.groq.com|stt"] = transcript("two words")
        val progress = mutableListOf<String>()

        val report = run(audio = wav(64_000), progress = progress)

        assertEquals("64000 bytes of 16 kHz mono PCM is two seconds", 2000, report.audioMs)
        assertEquals(listOf("OpenAI", "Groq"), report.samples.map { it.provider })
        assertTrue(report.samples.all { it.stage == "Transcription" && it.ok && !it.offChain })
        assertEquals(listOf(3, 9), report.samples.map { it.chars })
        assertEquals(ProviderConfig.sttModelFor(prefs, Provider.OPENAI), report.samples[0].model)
        assertEquals(ProviderConfig.sttModelFor(prefs, Provider.GROQ), report.samples[1].model)
        assertEquals(listOf("api.openai.com", "api.groq.com"), hosts())
        assertEquals(
            listOf("Transcribing with OpenAI…", "Transcribing with Groq…"),
            progress.filter { it.startsWith("Transcribing with") },
        )
    }

    @Test fun `a keyed provider outside the chain is benchmarked too and marked as not in the chain`() {
        stt(Provider.GROQ, Provider.MISTRAL)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        answers["api.groq.com|stt"] = transcript("a")
        answers["api.mistral.ai|stt"] = transcript("b")

        val report = run()

        val byProvider = report.samples.associateBy { it.provider }
        assertFalse(byProvider.getValue("Groq").offChain)
        assertTrue(byProvider.getValue("Mistral").offChain)
        assertEquals("the chain provider comes first", "Groq", report.samples.first().provider)
    }

    @Test fun `a provider without a key is never called`() {
        stt(Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.OPENAI, Provider.GROQ))
        answers["api.groq.com|stt"] = transcript("x")

        val report = run()

        assertEquals(listOf("Groq"), report.samples.map { it.provider })
        assertEquals(listOf("api.groq.com"), hosts())
    }

    @Test fun `a failing provider is reported with its error and the run goes on to the next one`() {
        stt(Provider.GROQ, Provider.OPENAI)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ, Provider.OPENAI))
        answers["api.groq.com|stt"] = 500 to """{"error":{"message":"boom"}}"""
        answers["api.openai.com|stt"] = transcript("fine")

        val report = run()

        val groq = report.samples[0]
        assertFalse(groq.ok)
        assertEquals("HTTP 500: boom", groq.error)
        assertEquals(0, groq.chars)
        assertTrue(report.samples[1].ok)
    }

    @Test fun `an empty transcript is a failed sample with a readable reason`() {
        stt(Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        answers["api.groq.com|stt"] = 200 to """{"text":"   "}"""

        val s = run().samples.single()

        assertFalse(s.ok)
        assertEquals(ctx.getString(R.string.benchmark_error_empty_transcript), s.error)
    }

    @Test fun `a benchmark never parks a provider, however badly it fails`() {
        stt(Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        answers["api.groq.com|stt"] = 402 to """{"error":{"message":"insufficient balance"}}"""

        val s = run().samples.single()

        assertFalse(s.ok)
        assertFalse(ProviderHealth.isBlocked(prefs, Provider.GROQ, ProviderConfig.Purpose.STT))
        assertNull(ProviderHealth.blocked(prefs, Provider.GROQ, ProviderConfig.Purpose.STT))
    }

    @Test fun `the pinned language and the dictionary vocabulary go to the provider`() {
        stt(Provider.OPENAI)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.OPENAI))
        prefs.edit().putString(AppPrefs.KEY_STT_LANGUAGE, "de").commit()
        DictionaryManager.upsert(ctx, DictEntry(1, "verbatim", "Verbatide"))
        answers["api.openai.com|stt"] = transcript("x")

        run()

        val body = requests.single().body as MultipartBody
        val fields =
            body.parts.associate { part ->
                val name = Regex("name=\"([^\"]+)\"").find(part.headers!!["Content-Disposition"]!!)!!.groupValues[1]
                name to if (name == "file") "" else Buffer().also { part.body.writeTo(it) }.readUtf8()
            }
        assertEquals("de", fields["language"])
        assertTrue(fields["prompt"]!!.contains("Verbatide"))
        assertEquals("Bearer stt-openai", requests.single().header("Authorization"))
    }

    // ---- the cleanup stage ----------------------------------------------------------------------

    @Test fun `cleanup runs on the raw text with the chat key and is a separate stage`() {
        stt(Provider.GROQ)
        chat(Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.CHAT, listOf(Provider.GROQ))
        answers["api.groq.com|stt"] = transcript("hello there")
        answers["api.groq.com|chat"] = completion("Hello there.")
        val progress = mutableListOf<String>()

        val report = run(rawText = "hello there um", progress = progress)

        assertEquals(listOf("Transcription", "Cleanup"), report.samples.map { it.stage })
        val cleanup = report.samples[1]
        assertTrue(cleanup.ok)
        assertEquals(12, cleanup.chars)
        assertEquals(ProviderConfig.chatModelFor(prefs, Provider.GROQ), cleanup.model)
        assertEquals("hello there um".length, report.textChars)
        val chatRequest = requests.last()
        assertEquals("Bearer chat-groq", chatRequest.header("Authorization"))
        val sent = Buffer().also { chatRequest.body!!.writeTo(it) }.readUtf8()
        assertTrue("the raw text is what is cleaned", sent.contains("hello there um"))
        assertTrue(progress.contains("Cleaning up with Groq…"))
    }

    @Test fun `without raw text the cleanup stage is skipped entirely`() {
        stt(Provider.GROQ)
        chat(Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.CHAT, listOf(Provider.GROQ))
        answers["api.groq.com|stt"] = transcript("x")

        val report = run(rawText = "   ")

        assertEquals(listOf("Transcription"), report.samples.map { it.stage })
        assertEquals("only the transcription request was made", 1, requests.size)
    }

    @Test fun `an empty cleanup answer and an off-chain cleanup provider are both reported`() {
        chat(Provider.GROQ, Provider.OPENAI)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.CHAT, listOf(Provider.GROQ))
        answers["api.groq.com|chat"] = 200 to """{"choices":[{"message":{"content":""}}]}"""
        answers["api.openai.com|chat"] = completion("Fine.")

        val report = run(rawText = "text")

        val groq = report.samples.first { it.provider == "Groq" }
        assertFalse(groq.ok)
        assertFalse(groq.offChain)
        val openai = report.samples.first { it.provider == "OpenAI" }
        assertTrue(openai.ok)
        assertTrue(openai.offChain)
    }

    @Test fun `a failing cleanup provider does not park it either`() {
        chat(Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.CHAT, listOf(Provider.GROQ))
        answers["api.groq.com|chat"] = 402 to """{"error":{"message":"insufficient balance"}}"""

        val s = run(rawText = "text").samples.single()

        assertFalse(s.ok)
        assertTrue(s.error.startsWith("HTTP 402"))
        assertFalse(ProviderHealth.isBlocked(prefs, Provider.GROQ, ProviderConfig.Purpose.CHAT))
    }

    // ---- cancelling and the local stage ---------------------------------------------------------

    @Test fun `cancelling before the first provider sends nothing`() {
        stt(Provider.GROQ)
        chat(Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))

        val report = run(rawText = "text", cancelled = { true })

        assertTrue(report.samples.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test fun `cancelling after one provider keeps its result and skips the rest, cleanup included`() {
        stt(Provider.GROQ, Provider.OPENAI)
        chat(Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ, Provider.OPENAI))
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.CHAT, listOf(Provider.GROQ))
        answers["api.groq.com|stt"] = transcript("kept")
        answers["api.openai.com|stt"] = transcript("never asked")

        val report = run(rawText = "text", cancelled = { requests.isNotEmpty() })

        assertEquals(listOf("Groq"), report.samples.map { it.provider })
        assertEquals(listOf("api.groq.com"), hosts())
    }

    @Test fun `the on-device stage with nothing installed adds no rows and never leaves the flag set`() {
        assertFalse(BenchmarkRunner.localRunning)

        val report = run()

        assertTrue(report.samples.isEmpty())
        assertFalse(BenchmarkRunner.localRunning)
    }

    @Test fun `a recording that is only a header has no length and no on-device decode`() {
        val report = run(audio = ByteArray(44))

        assertEquals(0, report.audioMs)
        assertTrue(report.samples.isEmpty())
    }

    // ---- the report text ------------------------------------------------------------------------

    private fun sample(
        stage: String,
        provider: String,
        ms: Long,
        ok: Boolean = true,
        chars: Int = 0,
        error: String = "",
        offChain: Boolean = false,
    ) = Sample(stage, provider, "model-$provider", ms, ok, chars, error, offChain)

    @Test fun `fastest is the quickest successful sample of that stage`() {
        val report =
            BenchmarkRunner.Report(
                1000,
                10,
                listOf(
                    sample("Transcription", "Slow", 3000, chars = 5),
                    sample("Transcription", "Quick but failed", 100, ok = false, error = "x"),
                    sample("Transcription", "Quick", 900, chars = 5),
                    sample("Cleanup", "Other stage", 50, chars = 5),
                ),
            )

        assertEquals("Quick", report.fastest("Transcription")!!.provider)
        assertEquals("Other stage", report.fastest("Cleanup")!!.provider)
        assertNull(report.fastest("Nonexistent"))
        assertNull(BenchmarkRunner.Report(0, 0, listOf(sample("Cleanup", "A", 1, ok = false))).fastest("Cleanup"))
    }

    @Test fun `the report lists each stage fastest first, with failures last and their error shortened and redacted`() {
        val key = "sk-" + "a".repeat(40)
        val report =
            BenchmarkRunner.Report(
                12_345,
                40,
                listOf(
                    sample("Transcription", "Broken", 10, ok = false, error = "HTTP 401: bad key $key " + "x".repeat(200)),
                    sample("Transcription", "Slow", 2_500, chars = 7),
                    sample("Transcription", "Fast", 1_200, chars = 12, offChain = true),
                    sample("Cleanup", "Tidy", 800, chars = 30),
                ),
            )

        val lines = report.asText(ctx).lines()

        assertEquals("Verbatide benchmark — 12.3 s audio, 40 chars input", lines[0])
        val transcription = lines.indexOf("Transcription")
        val cleanup = lines.indexOf("Cleanup")
        assertTrue(transcription in 1 until cleanup)
        assertEquals("  Fast · model-Fast · not in chain · 1.2s · 12 chars", lines[transcription + 1])
        assertEquals("  Slow · model-Slow · 2.5s · 7 chars", lines[transcription + 2])
        val broken = lines[transcription + 3]
        assertTrue(broken, broken.startsWith("  Broken · model-Broken · - · HTTP 401"))
        assertFalse("a key never reaches the shared report", broken.contains(key))
        assertTrue("the error is cut to 90 characters", broken.substringAfter("- · ").length <= 90)
        assertEquals("  Tidy · model-Tidy · 0.8s · 30 chars", lines[cleanup + 1])
    }

    @Test fun `a stage with no samples is left out of the report`() {
        val text = BenchmarkRunner.Report(1000, 0, listOf(sample("Cleanup", "Only", 100, chars = 1))).asText(ctx)

        assertFalse(text.contains("Transcription"))
        assertTrue(text.contains("Cleanup"))
        assertFalse("no trailing whitespace", text.endsWith("\n"))
    }

    @Test fun `a successful sample with no characters shows no character count`() {
        val text = BenchmarkRunner.Report(1000, 0, listOf(sample("Transcription", "Quiet", 100, chars = 0))).asText(ctx)

        assertFalse(text.contains("chars ·") || text.trimEnd().endsWith("chars"))
        assertTrue(text.trimEnd().endsWith("0.1s"))
    }
}

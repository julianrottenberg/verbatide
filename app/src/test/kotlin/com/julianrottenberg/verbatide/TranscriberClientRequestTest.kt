package com.julianrottenberg.verbatide

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Pins the exact HTTP request [TranscriberClient.transcribe] builds per provider.
 * The network is stubbed with an interceptor that records the request and answers
 * with a canned body, so no socket is opened and no extra dependency is needed.
 */
class TranscriberClientRequestTest {
    private lateinit var originalClient: OkHttpClient
    private val seen = AtomicReference<Request?>(null)
    private val calls = AtomicInteger(0)

    @Before
    fun rememberClient() {
        originalClient = TranscriberClient.client
    }

    @After
    fun restoreClient() {
        TranscriberClient.client = originalClient
    }

    @Test
    fun `openai auto asks for verbose json and omits language`() {
        stub()
        val exchange = send(apiKey = "sk-test")

        val request = seen.get()!!
        assertEquals(OPENAI, request.url.toString())
        assertEquals("Bearer sk-test", request.header("Authorization"))

        val parts = fields(request.body as MultipartBody)
        assertEquals("whisper-1", value(parts, "model"))
        assertEquals("verbose_json", value(parts, "response_format"))
        assertTrue("file part present", names(parts).contains("file"))
        assertFalse("auto must not be sent as a field", names(parts).contains("language"))

        assertEquals("hi", exchange.result!!.text)
        assertEquals("en", exchange.result!!.language)
    }

    @Test
    fun `openai pins an explicit language as a form field`() {
        stub()
        send(language = "de")

        val parts = fields((seen.get()!!.body) as MultipartBody)
        assertEquals("de", value(parts, "language"))
        assertEquals("verbose_json", value(parts, "response_format"))
    }

    @Test
    fun `together sends auto explicitly and never response_format`() {
        stub()
        send(url = TOGETHER, language = "auto")

        assertEquals(TOGETHER, seen.get()!!.url.toString())
        val parts = fields((seen.get()!!.body) as MultipartBody)
        assertEquals("auto", value(parts, "language"))
        assertFalse("Together rejects verbose_json", names(parts).contains("response_format"))
    }

    @Test
    fun `minimax puts language in a header and also as a form field`() {
        stub()
        send(url = MINIMAX, language = "de")

        val request = seen.get()!!
        assertEquals(MINIMAX, request.url.toString())
        // MiniMax wants BCP-47 in a header rather than a form field.
        assertEquals("de", request.header("language"))

        val parts = fields(request.body as MultipartBody)
        assertFalse("MiniMax rejects verbose_json", names(parts).contains("response_format"))
        // Current behaviour: the generic language branch also adds the form field.
        assertEquals("de", value(parts, "language"))
    }

    @Test
    fun `openai vocabulary becomes one prompt field`() {
        stub()
        send(vocabulary = listOf("Kubernetes", "Verbatide"))

        val parts = fields((seen.get()!!.body) as MultipartBody)
        assertEquals("Kubernetes, Verbatide", value(parts, "prompt"))
        assertFalse(names(parts).contains("context_bias"))
    }

    @Test
    fun `mistral vocabulary becomes repeated context_bias fields`() {
        stub()
        send(url = MISTRAL, vocabulary = listOf("Kubernetes", "Verbatide"))

        val parts = fields((seen.get()!!.body) as MultipartBody)
        val bias = parts.filter { it.first == "context_bias" }.map { it.second }
        assertEquals(listOf("Kubernetes", "Verbatide"), bias)
        assertFalse("Mistral documents no prompt field", names(parts).contains("prompt"))
    }

    @Test
    fun `audio over the cap fails before any request is made`() {
        stub()
        val exchange = send(wav = ByteArray(TranscriberClient.MAX_WAV_BYTES + 1))

        assertNull("no call for an oversized upload", exchange.call)
        assertEquals("the interceptor must never run", 0, calls.get())
        assertNull(exchange.result!!.text)
        assertTrue(
            "unexpected error: ${exchange.result.error}",
            exchange.result.error!!.contains("too large"),
        )
    }

    @Test
    fun `the request on the wire is byte for byte the one built from a joined WAV`() {
        stub()
        val pcm = ByteArray(40_000) { (it * 13 + it / 5).toByte() }
        val sent = CountDownLatch(1)
        TranscriberClient.transcribe(
            audio = WavAudio.fromPcm(pcm),
            apiKey = "sk-test",
            sttUrl = OPENAI,
            language = "de",
        ) { sent.countDown() }
        assertTrue(sent.await(5, TimeUnit.SECONDS))
        val actual = seen.get()!!.body as MultipartBody

        // The same parts, with the file part as the old code built it: the whole WAV in one array.
        val oldStyle = MultipartBody.Builder(actual.boundary).setType(MultipartBody.FORM)
        for (part in actual.parts) {
            val isFile = part.headers?.get("Content-Disposition")?.contains("filename=") == true
            val body = if (isFile) WavWriter.encode(pcm).toRequestBody("audio/wav".toMediaType()) else part.body
            oldStyle.addPart(part.headers, body)
        }
        val expected = oldStyle.build()

        assertEquals("Content-Length", expected.contentLength(), actual.contentLength())
        val expectedBytes = Buffer().also { expected.writeTo(it) }.readByteArray()
        val actualBytes = Buffer().also { actual.writeTo(it) }.readByteArray()
        assertEquals(expectedBytes.size.toLong(), actual.contentLength())
        assertTrue("same bytes", expectedBytes.contentEquals(actualBytes))
    }

    @Test
    fun `budget grows with audio length inside its bounds`() {
        val tiny = TranscriberClient.budgetMs(WavAudio.fromWav(ByteArray(44 + 3200)))
        val oneMinute = TranscriberClient.budgetMs(WavAudio.fromWav(ByteArray(44 + 32_000 * 60)))
        val tenMinutes = TranscriberClient.budgetMs(WavAudio.fromWav(ByteArray(44 + 32_000 * 600)))

        assertEquals(45_000L, tiny)
        assertEquals(90_000L, oneMinute)
        assertEquals(180_000L, tenMinutes)
        for (b in listOf(tiny, oneMinute, tenMinutes)) {
            assertTrue("$b below floor", b >= 45_000L)
            assertTrue("$b above ceiling", b <= 180_000L)
        }
    }

    @Test
    fun `http 401 surfaces the provider message`() {
        stub(code = 401, body = """{"error":{"message":"bad key"}}""")
        val exchange = send()

        val result = exchange.result!!
        assertNull(result.text)
        assertTrue("unexpected error: ${result.error}", result.error!!.contains("bad key"))
        assertTrue("status should be kept: ${result.error}", result.error.contains("401"))
    }

    // --- helpers -----------------------------------------------------------

    private class Exchange(val call: Call?, val result: TranscriberClient.Result?)

    /** Replaces the shared client with one that records and answers locally. */
    private fun stub(
        code: Int = 200,
        body: String = """{"text":"hi","language":"en"}""",
    ) {
        TranscriberClient.client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    calls.incrementAndGet()
                    val request = chain.request()
                    seen.set(request)
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code == 200) "OK" else "Error")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
    }

    private fun send(
        wav: ByteArray = wav(3200),
        apiKey: String = "sk-test",
        url: String = OPENAI,
        model: String = "whisper-1",
        language: String? = null,
        vocabulary: List<String> = emptyList(),
    ): Exchange {
        val latch = CountDownLatch(1)
        val holder = AtomicReference<TranscriberClient.Result?>(null)
        val call =
            TranscriberClient.transcribe(
                audio = WavAudio.fromWav(wav),
                apiKey = apiKey,
                sttUrl = url,
                sttModel = model,
                language = language,
                vocabulary = vocabulary,
            ) {
                holder.set(it)
                latch.countDown()
            }
        assertTrue("callback within 5 s", latch.await(5, TimeUnit.SECONDS))
        return Exchange(call, holder.get())
    }

    /** 44 header bytes plus the given number of silent PCM bytes. */
    private fun wav(pcmBytes: Int): ByteArray = ByteArray(44 + pcmBytes)

    private fun names(parts: List<Pair<String, String>>): List<String> = parts.map { it.first }

    private fun value(
        parts: List<Pair<String, String>>,
        name: String,
    ): String? = parts.firstOrNull { it.first == name }?.second

    /**
     * Splits a multipart body into name/value pairs. The file part's binary
     * payload is replaced by [FILE_MARKER] instead of being decoded as text.
     */
    private fun fields(body: MultipartBody): List<Pair<String, String>> {
        val buffer = Buffer()
        body.writeTo(buffer)
        return buffer
            .readUtf8()
            .split("--${body.boundary}")
            .mapNotNull { raw ->
                val part = raw.trim('\r', '\n')
                val headerEnd = part.indexOf("\r\n\r\n")
                if (part.isEmpty() || part == "--" || headerEnd < 0) return@mapNotNull null
                val headers = part.substring(0, headerEnd)
                val name = NAME.find(headers)?.groupValues?.get(1) ?: return@mapNotNull null
                val value = if (headers.contains("filename=")) FILE_MARKER else part.substring(headerEnd + 4)
                name to value
            }
    }

    private companion object {
        const val OPENAI = "https://api.openai.com/v1/audio/transcriptions"
        const val TOGETHER = "https://api.together.ai/v1/audio/transcriptions"
        const val MINIMAX = "https://api.minimax.io/v1/audio/transcriptions"
        const val MISTRAL = "https://api.mistral.ai/v1/audio/transcriptions"
        const val FILE_MARKER = "<file>"
        val NAME = Regex("name=\"([^\"]+)\"")
    }
}

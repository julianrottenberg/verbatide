package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.DictEntry
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.ProviderHealth
import com.julianrottenberg.verbatide.RedoTranscribe
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.TranscriberClient
import com.julianrottenberg.verbatide.VoiceCommands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Re-transcribing a kept recording from History. The network is stubbed through
 * [TranscriberClient.client]: an interceptor answers per host and records every
 * request, so no socket is opened.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class RedoTranscribeTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(ctx)

    private lateinit var originalClient: OkHttpClient
    private val requests = CopyOnWriteArrayList<Request>()

    /** Canned answer per request host; a host not in the map gets a 404. */
    private val answers = mutableMapOf<String, Pair<Int, String>>()

    /** Held by the stub until the test opens it, to cancel a request that is still in flight. */
    private var gate: CountDownLatch? = null

    @Before
    fun setUp() {
        originalClient = TranscriberClient.client
        SecurePrefs.allowPlaintext(ctx)
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, false).commit()
        TranscriberClient.client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    requests += request
                    gate?.await(5, TimeUnit.SECONDS)
                    val (code, body) = answers[request.url.host] ?: (404 to "{}")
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

    @After
    fun tearDown() {
        TranscriberClient.client = originalClient
        gate?.countDown()
    }

    private fun wav(pcmBytes: Int = 3200): ByteArray = ByteArray(44 + pcmBytes)

    private fun withKeys(vararg providers: Provider) {
        providers.forEach { assertTrue(SecurePrefs.putSttApiKey(ctx, "key-${it.name.lowercase()}", it)) }
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, providers.toList())
    }

    private fun redo(audio: ByteArray = wav()): RedoTranscribe.Outcome {
        val latch = CountDownLatch(1)
        val out = AtomicReference<RedoTranscribe.Outcome?>(null)
        RedoTranscribe.run(ctx, audio) {
            out.set(it)
            latch.countDown()
        }
        assertTrue("redo never finished", latch.await(10, TimeUnit.SECONDS))
        return out.get()!!
    }

    private fun parts(request: Request): Map<String, String> {
        val body = request.body as MultipartBody
        return body.parts.associate { part ->
            val name = Regex("name=\"([^\"]+)\"").find(part.headers!!["Content-Disposition"]!!)!!.groupValues[1]
            val buffer = Buffer()
            if (name != "file") part.body.writeTo(buffer)
            name to buffer.readUtf8()
        }
    }

    private fun text(
        t: String,
        language: String? = null,
    ) = 200 to if (language == null) """{"text":"$t"}""" else """{"text":"$t","language":"$language"}"""

    @Test fun `a successful redo returns the text with the provider, model and language it used`() {
        withKeys(Provider.GROQ)
        answers["api.groq.com"] = text("hello world", "english")

        val o = redo()

        assertEquals("hello world", o.text)
        assertNull(o.error)
        assertEquals("groq", o.provider)
        assertEquals(ProviderConfig.sttModelFor(prefs, Provider.GROQ), o.model)
        assertEquals("english", o.language)
        assertEquals(1, requests.size)
        val request = requests.single()
        assertEquals("Bearer key-groq", request.header("Authorization"))
        assertEquals(ProviderConfig.sttUrlFor(prefs, Provider.GROQ), request.url.toString())
    }

    @Test fun `the kept recording is uploaded as it is, header included`() {
        withKeys(Provider.GROQ)
        answers["api.groq.com"] = text("ok")
        val audio = wav(6400).also { it[10] = 7; it[44 + 100] = 9 }

        redo(audio)

        val buffer = Buffer()
        val filePart = (requests.single().body as MultipartBody).parts.first { it.headers!!["Content-Disposition"]!!.contains("name=\"file\"") }
        filePart.body.writeTo(buffer)
        val sent = buffer.readByteArray()
        assertEquals(audio.size, sent.size)
        assertTrue(audio.contentEquals(sent))
    }

    @Test fun `a pinned transcription language is sent and reported when the provider names none`() {
        withKeys(Provider.GROQ)
        prefs.edit().putString(AppPrefs.KEY_STT_LANGUAGE, "de").commit()
        answers["api.groq.com"] = text("hallo")

        val o = redo()

        assertEquals("de", parts(requests.single())["language"])
        assertEquals("de", o.language)
    }

    @Test fun `with automatic language nothing is pinned`() {
        withKeys(Provider.GROQ)
        answers["api.groq.com"] = text("hello")

        val o = redo()

        assertFalse(parts(requests.single()).containsKey("language"))
        assertNull(o.language)
    }

    @Test fun `dictionary replacements and inline voice commands are applied like in live dictation`() {
        withKeys(Provider.GROQ)
        assertTrue(DictionaryManager.upsert(ctx, DictEntry(1, "verbatim", "Verbatide")))
        answers["api.groq.com"] = text("I use verbatim. new paragraph. It is good.")

        val o = redo()

        assertEquals("I use Verbatide.\n\nIt is good.", o.text)
    }

    @Test fun `inline voice commands are left alone when they are switched off`() {
        withKeys(Provider.GROQ)
        prefs.edit().putBoolean(VoiceCommands.KEY_ENABLED, false).commit()
        answers["api.groq.com"] = text("done. new paragraph. next")

        assertEquals("done. new paragraph. next", redo().text)
    }

    @Test fun `a failing primary hands the same audio to the backup and reports the backup`() {
        withKeys(Provider.GROQ, Provider.OPENAI)
        answers["api.groq.com"] = 500 to """{"error":{"message":"boom"}}"""
        answers["api.openai.com"] = text("from the backup")

        val o = redo()

        assertEquals("from the backup", o.text)
        assertEquals("openai", o.provider)
        assertEquals(listOf("api.groq.com", "api.openai.com"), requests.map { it.url.host })
        assertEquals("Bearer key-openai", requests.last().header("Authorization"))
        assertEquals(ProviderConfig.sttModelFor(prefs, Provider.OPENAI), o.model)
    }

    @Test fun `an empty answer counts as a failure and moves on to the next provider`() {
        withKeys(Provider.GROQ, Provider.OPENAI)
        answers["api.groq.com"] = 200 to """{"text":""}"""
        answers["api.openai.com"] = text("second try")

        val o = redo()

        assertEquals("second try", o.text)
        assertEquals("openai", o.provider)
    }

    @Test fun `when every provider fails the user gets a readable error, no text and the last provider`() {
        withKeys(Provider.GROQ, Provider.OPENAI)
        answers["api.groq.com"] = 500 to "{}"
        answers["api.openai.com"] = 503 to "{}"

        val o = redo()

        assertNull(o.text)
        assertEquals("openai", o.provider)
        assertEquals("HTTP 503 (provider error)", o.error)
        assertEquals(2, requests.size)
    }

    @Test fun `a quota failure on the last provider parks it and a parked provider is tried after the healthy ones`() {
        withKeys(Provider.GROQ, Provider.OPENAI)
        answers["api.groq.com"] = 402 to """{"error":{"message":"insufficient balance"}}"""
        answers["api.openai.com"] = 500 to "{}"

        val first = redo()

        assertNull(first.text)
        assertEquals("HTTP 500 (provider error)", first.error)
        assertTrue("402 parks the provider", ProviderHealth.isBlocked(prefs, Provider.GROQ, ProviderConfig.Purpose.STT))
        assertFalse("a 5xx never parks", ProviderHealth.isBlocked(prefs, Provider.OPENAI, ProviderConfig.Purpose.STT))

        requests.clear()
        answers["api.openai.com"] = text("healthy first")
        val second = redo()

        assertEquals("healthy first", second.text)
        assertEquals("the healthy provider answered before the parked one was asked", listOf("api.openai.com"), requests.map { it.url.host })
        assertEquals("a success lifts the block on the provider that served", false, ProviderHealth.isBlocked(prefs, Provider.OPENAI, ProviderConfig.Purpose.STT))
    }

    @Test fun `without any API key nothing is sent and the user is told where to add one`() {
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))

        val o = redo()

        assertNull(o.text)
        assertEquals(ctx.getString(com.julianrottenberg.verbatide.R.string.redo_no_stt_provider), o.error)
        assertTrue(requests.isEmpty())
    }

    @Test fun `a custom provider without an address is skipped instead of falling back to another host`() {
        SecurePrefs.putSttApiKey(ctx, "custom-key", Provider.CUSTOM)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.CUSTOM))

        val o = redo()

        assertEquals(ctx.getString(com.julianrottenberg.verbatide.R.string.redo_no_stt_provider), o.error)
        assertTrue(requests.isEmpty())
    }

    @Test fun `on-device mode with no model installed fails closed and sends nothing`() {
        withKeys(Provider.GROQ)
        answers["api.groq.com"] = text("must not be used")
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).putBoolean(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, false).commit()

        val o = redo()

        assertNull(o.text)
        assertEquals(ctx.getString(com.julianrottenberg.verbatide.R.string.service_local_missing), o.error)
        assertTrue("audio must stay on the phone", requests.isEmpty())
    }

    @Test fun `on-device mode with no model uses the cloud only when that fallback is allowed`() {
        withKeys(Provider.GROQ)
        answers["api.groq.com"] = text("cloud text")
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).putBoolean(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, true).commit()

        val o = redo()

        assertEquals("cloud text", o.text)
        assertEquals("groq", o.provider)
        assertEquals(1, requests.size)
    }

    @Test fun `cancelling while the upload is in flight delivers nothing`() {
        withKeys(Provider.GROQ)
        answers["api.groq.com"] = text("too late")
        gate = CountDownLatch(1)
        val delivered = CountDownLatch(1)

        val handle = RedoTranscribe.run(ctx, wav()) { delivered.countDown() }
        handle.cancel()
        gate!!.countDown()

        assertFalse("a cancelled redo must stay silent", delivered.await(1, TimeUnit.SECONDS))
        assertFalse(handle.wanted)
    }

    @Test fun `runAsync resumes with the outcome`() {
        withKeys(Provider.GROQ)
        answers["api.groq.com"] = text("async text")

        val o = runBlocking { RedoTranscribe.runAsync(ctx, wav()) }

        assertEquals("async text", o.text)
    }

    @Test fun `cancelling the coroutine cancels the redo`() {
        withKeys(Provider.GROQ)
        answers["api.groq.com"] = text("never read")
        gate = CountDownLatch(1)
        val job = CoroutineScope(Dispatchers.Default).launch { RedoTranscribe.runAsync(ctx, wav()) }
        val deadline = System.currentTimeMillis() + 5_000
        while (requests.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals("the upload had started", 1, requests.size)

        runBlocking { job.cancelAndJoin() }
        gate!!.countDown()

        assertTrue(job.isCancelled)
    }
}

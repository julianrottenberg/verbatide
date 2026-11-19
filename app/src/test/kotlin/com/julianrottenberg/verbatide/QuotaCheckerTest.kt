package com.julianrottenberg.verbatide

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The usage check is the app's only background request, so its two halves are
 * tested for what they actually do: the label/pref bookkeeping that drives the
 * Diagnostics row, and [QuotaChecker.probe]'s verdicts against a real local
 * HTTP server (the provider can answer with any status and any body).
 */
class QuotaCheckerTest {
    // Persisted keys, mirrored here because the test seeds prefs directly.
    private val keyLastCheck = "usage_last_check_at"

    private val running = mutableListOf<FakeApi>()

    @After
    fun stopServers() {
        running.forEach { it.close() }
    }

    // ------------------------------------------------------------------
    // Labels and scheduling
    // ------------------------------------------------------------------

    @Test
    fun `timeAgo stays coarse and switches units at the documented edges`() {
        assertEquals("just now", QuotaChecker.timeAgo(0L))
        assertEquals("just now", QuotaChecker.timeAgo(119_999L))
        assertEquals("2 min ago", QuotaChecker.timeAgo(2 * 60 * 1000L))
        assertEquals("59 min ago", QuotaChecker.timeAgo(59 * 60 * 1000L))
        assertEquals("1 h ago", QuotaChecker.timeAgo(60 * 60 * 1000L))
        assertEquals("23 h ago", QuotaChecker.timeAgo(23 * 60 * 60 * 1000L))
        assertEquals("1 d ago", QuotaChecker.timeAgo(QuotaChecker.DAY_MS))
        assertEquals("3 d ago", QuotaChecker.timeAgo(3 * QuotaChecker.DAY_MS))
    }

    @Test
    fun `timeUntil counts down instead of reading like an age`() {
        assertEquals("due now", QuotaChecker.timeUntil(0L))
        assertEquals("due now", QuotaChecker.timeUntil(-5_000L))
        assertEquals("in <1 min", QuotaChecker.timeUntil(59_999L))
        assertEquals("in 1 min", QuotaChecker.timeUntil(60_000L))
        assertEquals("in 59 min", QuotaChecker.timeUntil(59 * 60 * 1000L))
        assertEquals("in 1 h", QuotaChecker.timeUntil(60 * 60 * 1000L))
        assertEquals("in 23 h", QuotaChecker.timeUntil(23 * 60 * 60 * 1000L))
        assertEquals("in 1 d", QuotaChecker.timeUntil(QuotaChecker.DAY_MS))
        assertEquals("in 2 d", QuotaChecker.timeUntil(2 * QuotaChecker.DAY_MS + 1))
    }

    @Test
    fun `a check is due when none was recorded and again after a full day`() {
        val now = 1_700_000_000_000L
        assertTrue(QuotaChecker.needsDailyCheck(FakePrefs(), now))
        assertFalse(QuotaChecker.needsDailyCheck(FakePrefs(mapOf(keyLastCheck to now - 1000L)), now))
        assertFalse(
            QuotaChecker.needsDailyCheck(
                FakePrefs(mapOf(keyLastCheck to now - QuotaChecker.DAY_MS + 1)),
                now,
            ),
        )
        assertTrue(
            QuotaChecker.needsDailyCheck(
                FakePrefs(mapOf(keyLastCheck to now - QuotaChecker.DAY_MS)),
                now,
            ),
        )
    }

    @Test
    fun `nextIn is zero until a check exists and clamps once the day is over`() {
        val now = 1_700_000_000_000L
        assertEquals(0L, QuotaChecker.nextIn(FakePrefs(), now))
        assertEquals(
            23L * 60 * 60 * 1000,
            QuotaChecker.nextIn(FakePrefs(mapOf(keyLastCheck to now - 60 * 60 * 1000L)), now),
        )
        assertEquals(0L, QuotaChecker.nextIn(FakePrefs(mapOf(keyLastCheck to now - 2 * QuotaChecker.DAY_MS)), now))
    }

    @Test
    fun `lastCheckAt and lastSummary report nothing recorded instead of throwing`() {
        val prefs = FakePrefs()
        assertEquals(0L, QuotaChecker.lastCheckAt(prefs))
        assertEquals("", QuotaChecker.lastSummary(prefs))

        prefs.edit().putLong(keyLastCheck, 1234L).putString("usage_last_check_summary", "OpenAI: OK").apply()
        assertEquals(1234L, QuotaChecker.lastCheckAt(prefs))
        assertEquals("OpenAI: OK", QuotaChecker.lastSummary(prefs))
    }

    @Test
    fun `the daily check stays off unless enabled and a cloud path is in use`() {
        val on = mapOf(QuotaChecker.KEY_DAILY_CHECK to true)

        // Off by default, even on a fully cloud setup.
        assertFalse(
            QuotaChecker.dailyCheckWanted(
                FakePrefs(mapOf(AppPrefs.KEY_USE_LOCAL to false, AppPrefs.KEY_CLEANUP_ON to true)),
            ),
        )
        // Enabled, but everything runs on device.
        assertFalse(QuotaChecker.dailyCheckWanted(FakePrefs(on)))
        // Cloud transcription because on-device was switched off.
        assertTrue(QuotaChecker.dailyCheckWanted(FakePrefs(on + (AppPrefs.KEY_USE_LOCAL to false))))
        // On-device with the cloud fallback allowed.
        assertTrue(QuotaChecker.dailyCheckWanted(FakePrefs(on + (AppPrefs.KEY_LOCAL_CLOUD_FALLBACK to true))))
        // On-device dictation but cloud cleanup.
        assertTrue(QuotaChecker.dailyCheckWanted(FakePrefs(on + (AppPrefs.KEY_CLEANUP_ON to true))))
    }

    // ------------------------------------------------------------------
    // checkKey paths that decide before any network call
    // ------------------------------------------------------------------

    @Test
    fun `checkKey refuses providers without a chat endpoint`() {
        assertEquals(
            QuotaChecker.KeyCheck.NOT_CHECKABLE,
            QuotaChecker.checkKey(FakePrefs(), Provider.FAL, "fal-key"),
        )
    }

    @Test
    fun `checkKey refuses a Custom endpoint because its addresses differ`() {
        assertEquals(
            QuotaChecker.KeyCheck.NOT_CHECKABLE,
            QuotaChecker.checkKey(FakePrefs(), Provider.CUSTOM, "custom-key"),
        )
    }

    @Test
    fun `checkKey refuses a blank key`() {
        assertEquals(
            QuotaChecker.KeyCheck.NOT_CHECKABLE,
            QuotaChecker.checkKey(FakePrefs(), Provider.MISTRAL, "   "),
        )
    }

    // ------------------------------------------------------------------
    // probe against a real local server
    // ------------------------------------------------------------------

    @Test
    fun `probe reports OK for a normal chat completion`() {
        val api =
            serve(
                200,
                """{"id":"chatcmpl-1","choices":[{"message":{"role":"assistant","content":"ok"}}]}""",
            )
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.OK, "OK"), QuotaChecker.probe(api.url, "gpt-4o-mini", "sk-test"))
    }

    @Test
    fun `probe sends a POST with a bearer token and a tiny chat request`() {
        val api = serve(200, """{"choices":[]}""")
        QuotaChecker.probe(api.url, "gpt-4o-mini", "sk-test-123")

        val request = api.awaitRequest()
        assertEquals("POST", request.method)
        assertEquals("Bearer sk-test-123", request.authorization)
        assertTrue("content type was ${request.contentType}", request.contentType.orEmpty().startsWith("application/json"))

        val json = JSONObject(request.body)
        assertEquals("gpt-4o-mini", json.getString("model"))
        assertEquals(8, json.getInt("max_tokens"))
        assertEquals(0.0, json.getDouble("temperature"), 0.0)
        val message = json.getJSONArray("messages").getJSONObject(0)
        assertEquals("user", message.getString("role"))
        assertEquals("ok", message.getString("content"))
        // Localhost is not a MiniMax host, so no reasoning override is added.
        assertFalse(json.has("reasoning_effort"))
    }

    @Test
    fun `probe treats a 401 as a rejected key`() {
        val api = serve(401, """{"error":{"message":"invalid api key"}}""")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.BLOCKED, "key rejected"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `probe treats a 403 as a rejected key`() {
        val api = serve(403, """{"error":"forbidden"}""")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.BLOCKED, "key rejected"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `probe treats a 402 as out of quota`() {
        val api = serve(402, """{"error":{"message":"payment required"}}""")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.BLOCKED, "out of quota"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `probe does not block a provider on a 429 rate limit`() {
        val api = serve(429, """{"error":"rate limit exceeded"}""")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.OK, "rate limited"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `probe leaves a 500 inconclusive`() {
        val api = serve(500, """{"error":"internal server error"}""")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.UNKNOWN, "HTTP 500"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `a server error stays inconclusive even when its page mentions credit or billing`() {
        val api = serve(503, """<html><body>Service unavailable. Check our credit and billing status page.</body></html>""")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.UNKNOWN, "HTTP 503"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `probe still rejects a key by status when the 403 body is an HTML page`() {
        val api = serve(403, "<!DOCTYPE html><html><body>Access denied</body></html>")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.BLOCKED, "key rejected"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `probe reports the status when the error body is not JSON`() {
        val api = serve(400, "bad request")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.UNKNOWN, "HTTP 400"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `probe reads an exhausted balance out of a non-402 body`() {
        // Providers do not all use 402 for an empty account; the body is the
        // signal the block decision is really based on.
        val api = serve(400, """{"error":{"message":"insufficient balance"}}""")
        assertEquals(QuotaChecker.Probe(QuotaChecker.Verdict.BLOCKED, "out of quota"), QuotaChecker.probe(api.url, "m", "k"))
    }

    @Test
    fun `probe reports UNKNOWN instead of throwing when the server is gone`() {
        val api = serve(200, "{}")
        val url = api.url
        api.close()
        running.remove(api)
        assertEquals(QuotaChecker.Verdict.UNKNOWN, QuotaChecker.probe(url, "m", "k").verdict)
    }

    // ------------------------------------------------------------------

    private class RecordedRequest(
        val method: String,
        val authorization: String?,
        val contentType: String?,
        val body: String,
    )

    /** One-request HTTP server; [awaitRequest] gives the probe a moment to arrive. */
    private class FakeApi(
        status: Int,
        body: String,
    ) {
        private val executor = Executors.newSingleThreadExecutor()
        private var recorded: RecordedRequest? = null
        private val lock = Object()

        val server: HttpServer =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/v1/chat/completions") { exchange ->
                    val text = exchange.requestBody.bufferedReader().use { it.readText() }
                    synchronized(lock) {
                        recorded =
                            RecordedRequest(
                                exchange.requestMethod,
                                exchange.requestHeaders.getFirst("Authorization"),
                                exchange.requestHeaders.getFirst("Content-Type"),
                                text,
                            )
                        lock.notifyAll()
                    }
                    val bytes = body.toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
                this.executor = this@FakeApi.executor
                start()
            }

        val url get() = "http://127.0.0.1:${server.address.port}/v1/chat/completions"

        fun awaitRequest(): RecordedRequest {
            synchronized(lock) {
                val deadline = System.currentTimeMillis() + 5_000
                while (recorded == null) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) throw AssertionError("probe request never reached the server")
                    lock.wait(left)
                }
                return recorded!!
            }
        }

        fun close() {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun serve(
        status: Int,
        body: String,
    ): FakeApi = FakeApi(status, body).also { running += it }
}

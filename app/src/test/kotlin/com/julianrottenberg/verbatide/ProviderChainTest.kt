package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeHealth : HealthStore {
    val parked = mutableListOf<Pair<Provider, String>>()
    val ok = mutableListOf<Provider>()

    override fun park(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        reason: String,
    ) {
        parked += provider to reason
    }

    override fun recordSuccess(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
    ) {
        ok += provider
    }
}

/** Collects every reply callback so a test decides when, and whether, each provider answers. */
private class ManualStt : SttTransport, ChatTransport {
    class Pending(
        val provider: Provider,
        val onResult: (Reply) -> Unit,
    ) {
        var cancelled = false
    }

    val calls = mutableListOf<Pending>()

    private fun record(
        provider: Provider,
        onResult: (Reply) -> Unit,
    ): Cancellable {
        val p = Pending(provider, onResult)
        calls += p
        return Cancellable { p.cancelled = true }
    }

    override fun transcribe(
        provider: Provider,
        wav: ByteArray,
        language: String?,
        vocabulary: List<String>,
        onResult: (Reply) -> Unit,
    ) = record(provider, onResult)

    override fun cleanup(
        provider: Provider,
        request: CleanupRequest,
        onResult: (Reply) -> Unit,
    ) = record(provider, onResult)

    fun providers() = calls.map { it.provider }
}

private class FakeTimer : AttemptTimer {
    class Task(
        val run: () -> Unit,
    ) {
        var cancelled = false
    }

    val tasks = mutableListOf<Task>()

    override fun schedule(
        delayMs: Long,
        task: () -> Unit,
    ): Cancellable {
        val t = Task(task)
        tasks += t
        return Cancellable { t.cancelled = true }
    }

    fun fireLast() = tasks.last().run()
}

class ProviderChainTest {
    private val a = Provider.MISTRAL
    private val b = Provider.MINIMAX
    private val health = FakeHealth()
    private val transport = ManualStt()
    private var outcome: ChainOutcome? = null
    private var token = 1
    private val switches = mutableListOf<Triple<Provider, Provider, FallbackPolicy.Step.TryNext>>()

    private val listener =
        object : ChainListener {
            override fun onSwitch(
                from: Provider,
                to: Provider,
                step: FallbackPolicy.Step.TryNext,
                error: String?,
                ms: Long,
            ) {
                switches += Triple(from, to, step)
            }
        }

    private fun chain(
        providers: List<Provider> = listOf(a, b),
        timer: AttemptTimer? = null,
        listener: ChainListener = this.listener,
    ): ProviderChain {
        val mine = token
        return ProviderChain(
            ProviderConfig.Purpose.STT,
            providers,
            health,
            isCurrent = { token == mine },
            timer = timer,
            attemptTimeoutMs = if (timer != null) 45_000 else 0,
            listener = listener,
        )
    }

    private fun run(c: ProviderChain = chain()) = c.runStt(transport, ByteArray(0), null, emptyList()) { outcome = it }

    private fun answer(
        index: Int,
        text: String?,
        error: String? = null,
    ) = transport.calls[index].onResult(Reply(text, error))

    @Test fun `first provider succeeds`() {
        run()
        answer(0, "hello")
        val o = outcome as ChainOutcome.Accepted
        assertEquals(a, o.provider)
        assertEquals(0, o.index)
        assertEquals("hello", o.text)
        assertEquals(listOf(a), health.ok)
        assertTrue(health.parked.isEmpty())
        assertEquals(listOf(a), transport.providers())
    }

    @Test fun `empty result moves on without parking`() {
        run()
        answer(0, "")
        assertTrue(health.parked.isEmpty())
        assertEquals(listOf(a, b), transport.providers())
        answer(1, "hi")
        assertEquals(b, (outcome as ChainOutcome.Accepted).provider)
        assertEquals(1, (outcome as ChainOutcome.Accepted).index)
    }

    @Test fun `quota 402 parks and moves on`() {
        run()
        answer(0, null, "HTTP 402: payment required")
        assertEquals(listOf(a), health.parked.map { it.first })
        assertEquals("HTTP 402 (out of quota)", health.parked.single().second)
        assertEquals(listOf(a, b), transport.providers())
        assertNull(outcome)
    }

    @Test fun `key rejected 401 on the last provider parks and fails`() {
        run()
        answer(0, null, "HTTP 401: invalid api key")
        answer(1, null, "HTTP 401: invalid api key")
        val o = outcome as ChainOutcome.Failed
        assertEquals(b, o.provider)
        assertTrue(o.parked)
        assertEquals(listOf(a, b), health.parked.map { it.first })
    }

    @Test fun `network error moves on without parking`() {
        run()
        answer(0, null, "Unable to resolve host")
        assertTrue(health.parked.isEmpty())
        assertEquals(listOf(a, b), transport.providers())
    }

    @Test fun `network error on the last provider fails without parking`() {
        run()
        answer(0, null, "HTTP 503")
        answer(1, null, "Unable to resolve host")
        val o = outcome as ChainOutcome.Failed
        assertEquals(b, o.provider)
        assertTrue(!o.parked)
        assertTrue(health.parked.isEmpty())
    }

    @Test fun `empty from the only provider fails with a null error`() {
        run(chain(listOf(a)))
        answer(0, null)
        assertNull((outcome as ChainOutcome.Failed).error)
    }

    @Test fun `cancellation between attempts stops the chain and suppresses the callback`() {
        val cancelling =
            object : ChainListener {
                override fun onSwitch(
                    from: Provider,
                    to: Provider,
                    step: FallbackPolicy.Step.TryNext,
                    error: String?,
                    ms: Long,
                ) {
                    token++
                }
            }
        run(chain(listener = cancelling))
        answer(0, null, "HTTP 503")
        assertEquals(listOf(a), transport.providers())
        assertNull(outcome)
    }

    @Test fun `a chain started after cancellation makes no request`() {
        val c = chain()
        token++
        run(c)
        assertTrue(transport.calls.isEmpty())
        assertNull(outcome)
    }

    @Test fun `a callback arriving after cancellation is dropped`() {
        run()
        token++
        answer(0, "late text")
        assertNull(outcome)
        assertTrue(health.ok.isEmpty())
        assertTrue(health.parked.isEmpty())
    }

    @Test fun `a late failure after cancellation does not park the provider`() {
        run()
        token++
        answer(0, null, "HTTP 402")
        assertTrue(health.parked.isEmpty())
        assertEquals(1, transport.calls.size)
    }

    @Test fun `cancelling the run aborts the call in flight and drops its answer`() {
        val handle = run()
        handle.cancel()
        assertTrue(transport.calls[0].cancelled)
        answer(0, "late")
        assertNull(outcome)
    }

    @Test fun `the switch callback names the providers and the step`() {
        run()
        answer(0, null, "HTTP 401")
        val (from, to, step) = switches.single()
        assertEquals(a, from)
        assertEquals(b, to)
        assertEquals(FallbackPolicy.Step.TryNext(true, "auth"), step)
    }

    @Test fun `a switch without parking says so`() {
        run()
        answer(0, "", null)
        assertEquals(FallbackPolicy.Step.TryNext(false, "empty result"), switches.single().third)
    }

    @Test fun `a timeout cancels that attempt and moves on, then ignores its late answer`() {
        val timer = FakeTimer()
        run(chain(timer = timer))
        timer.fireLast()
        assertTrue(transport.calls[0].cancelled)
        assertEquals(listOf(a, b), transport.providers())
        assertTrue(health.parked.isEmpty())
        answer(0, "too late")
        assertNull(outcome)
        answer(1, "fine")
        assertEquals(b, (outcome as ChainOutcome.Accepted).provider)
    }

    @Test fun `only the last provider timing out ends the dictation`() {
        val timer = FakeTimer()
        run(chain(timer = timer))
        timer.fireLast()
        assertNull(outcome)
        timer.fireLast()
        val o = outcome as ChainOutcome.Failed
        assertTrue(o.timedOut)
        assertEquals(b, o.provider)
        assertTrue(health.parked.isEmpty())
    }

    @Test fun `an answer cancels the attempt's timer`() {
        val timer = FakeTimer()
        run(chain(timer = timer))
        answer(0, "hi")
        assertTrue(timer.tasks.single().cancelled)
    }

    @Test fun `cleanup runs through the same chain`() {
        val request = CleanupRequest("raw", "p", PostProcessor.Reasoning.DEFAULT, null, emptyList(), "")
        chain().runCleanup(transport, request) { outcome = it }
        answer(0, null, "HTTP 402")
        answer(1, "Clean.")
        assertEquals("Clean.", (outcome as ChainOutcome.Accepted).text)
        assertEquals(listOf(a), health.parked.map { it.first })
    }

    @Test fun `parked reasons are summaries, never the raw provider text`() {
        run()
        answer(0, null, "HTTP 402: {\"echo\":\"my private transcript\"}")
        assertTrue(health.parked.none { it.second.contains("private") })
    }

    @Test fun `the dictation listener logs summaries and the switch message`() {
        val lines = mutableListOf<String>()
        val said = mutableListOf<String>()
        val l = DictationListener("STT", { "model-x" }, logAccepted = true, log = { lines += it }, announce = { said += it })
        run(chain(listener = l))
        answer(0, null, "HTTP 402: my private transcript")
        answer(1, "ok", null)
        assertEquals("STT ${a.displayName} attempt 1/2 (model-x)", lines[0])
        assertTrue(lines[1].startsWith("Switch: ${a.displayName} → ${b.displayName} (quota) after"))
        assertTrue(lines.none { it.contains("private") })
        assertEquals("${a.displayName} unavailable. Trying ${b.displayName}…", said.single())
        assertTrue(lines.last().contains("OK in"))
    }
}

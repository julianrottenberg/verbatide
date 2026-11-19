package com.julianrottenberg.verbatide

import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicBoolean

/** Something in flight that can be aborted: an OkHttp call, a fal job, a timer. */
fun interface Cancellable {
    fun cancel()
}

/**
 * Cancels a redo (History's re-transcribe or re-run cleanup) wherever it is:
 * the provider chain once it has started, or an on-device decode at its next
 * chunk via [wanted].
 */
class RedoHandle : Cancellable {
    @Volatile private var cancelled = false

    @Volatile var chain: Cancellable? = null
        set(value) {
            field = value
            if (cancelled) value?.cancel()
        }

    val wanted: Boolean get() = !cancelled

    override fun cancel() {
        cancelled = true
        chain?.cancel()
    }
}

/** What one provider answered, whatever the purpose. [error] is a raw provider string: never persist it. */
data class Reply(
    val text: String?,
    val error: String?,
    val language: String? = null,
)

/** One STT request. Production: [CloudSttTransport]; tests: a fake. */
interface SttTransport {
    fun transcribe(
        provider: Provider,
        audio: WavAudio,
        language: String?,
        vocabulary: List<String>,
        onResult: (Reply) -> Unit,
    ): Cancellable
}

/** Everything a cleanup request needs besides the provider. */
data class CleanupRequest(
    val text: String,
    val prompt: String,
    val reasoning: PostProcessor.Reasoning,
    val languageHint: String?,
    val keepTerms: List<String>,
    val toneInstruction: String,
)

/** One cleanup request. Production: [CloudChatTransport]; tests: a fake. */
interface ChatTransport {
    fun cleanup(
        provider: Provider,
        request: CleanupRequest,
        onResult: (Reply) -> Unit,
    ): Cancellable
}

/** The slice of [ProviderHealth] the chain writes, so tests need no SharedPreferences. */
interface HealthStore {
    /** Parks [provider] for 24 h. [reason] is already a [SafeError] summary. */
    fun park(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        reason: String,
    )

    /** The provider served a real request: lift any block and stamp the status row. */
    fun recordSuccess(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
    )
}

class PrefsHealthStore(
    private val prefs: SharedPreferences,
) : HealthStore {
    override fun park(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        reason: String,
    ) = ProviderHealth.block(prefs, provider, purpose, reason)

    override fun recordSuccess(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
    ) {
        ProviderHealth.clear(prefs, provider, purpose)
        ProviderHealth.markOk(prefs, provider, purpose)
    }
}

/** Schedules [task] on the chain's delivery thread after [delayMs]. */
fun interface AttemptTimer {
    fun schedule(
        delayMs: Long,
        task: () -> Unit,
    ): Cancellable
}

/** How one chain run ended. Exactly one is delivered, unless the run was cancelled. */
sealed interface ChainOutcome {
    data class Accepted(
        val provider: Provider,
        val index: Int,
        val text: String,
        val language: String?,
        val ms: Long,
    ) : ChainOutcome

    /** [error] is null for an empty answer. [parked] says the provider was parked on this attempt. */
    data class Failed(
        val provider: Provider,
        val index: Int,
        val error: String?,
        val ms: Long,
        val parked: Boolean,
        val timedOut: Boolean,
    ) : ChainOutcome
}

/** Side channel for logging and UI. Called on the delivery thread, after the health bookkeeping. */
interface ChainListener {
    fun onAttempt(
        provider: Provider,
        index: Int,
        total: Int,
    ) {}

    fun onSwitch(
        from: Provider,
        to: Provider,
        step: FallbackPolicy.Step.TryNext,
        error: String?,
        ms: Long,
    ) {}

    fun onAccepted(outcome: ChainOutcome.Accepted) {}

    fun onFailed(outcome: ChainOutcome.Failed) {}
}

/** Starts one attempt against [provider]; [onReply] may fire on any thread. Null means nothing to cancel. */
fun interface Attempt {
    fun run(
        provider: Provider,
        index: Int,
        onReply: (Reply) -> Unit,
    ): Cancellable?
}

/**
 * Walks [providers] for one [purpose]: one transport call per attempt, the
 * [FallbackPolicy] decides after each, the [health] store is updated, and the
 * [listener] hears about switches. The single implementation behind live
 * dictation, redo-transcribe and redo-cleanup.
 *
 * Threading: [Attempt.run] is called on whatever thread calls [start] (and, for
 * later attempts, on the delivery thread). Replies may arrive on any thread and
 * are handed to [post] before anything is evaluated, so the listener, the done
 * callback and every [isCurrent] check run on the delivery thread (the service
 * passes its main-thread handler; redo passes the default, which runs inline).
 *
 * Cancellation: [isCurrent] is checked before each attempt and before each
 * callback; once false the chain goes silent (no health writes, no callbacks).
 * [attemptTimeoutMs] > 0 needs a [timer]: a timed-out attempt is cancelled and
 * treated as a failed reply, so it moves on like any other failure.
 */
class ProviderChain(
    private val purpose: ProviderConfig.Purpose,
    private val providers: List<Provider>,
    private val health: HealthStore,
    private val isCurrent: () -> Boolean = { true },
    private val post: ((() -> Unit) -> Unit) = { it() },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val timer: AttemptTimer? = null,
    private val attemptTimeoutMs: Long = 0,
    private val listener: ChainListener = object : ChainListener {},
) {
    fun start(
        onDone: (ChainOutcome) -> Unit,
        attempt: Attempt,
    ): Cancellable = Run(onDone, attempt).also { it.next(0) }

    private inner class Run(
        private val onDone: (ChainOutcome) -> Unit,
        private val attempt: Attempt,
    ) : Cancellable {
        @Volatile private var stopped = false

        @Volatile private var inFlight: Cancellable? = null

        @Volatile private var timeout: Cancellable? = null
        private var generation = 0

        override fun cancel() {
            stopped = true
            inFlight?.cancel()
            timeout?.cancel()
        }

        fun next(index: Int) {
            if (stopped || !isCurrent()) return
            val provider = providers.getOrNull(index) ?: return
            listener.onAttempt(provider, index, providers.size)
            val startedAt = now()
            val settled = AtomicBoolean(false)
            val gen = ++generation

            fun evaluate(
                reply: Reply,
                timedOut: Boolean,
            ) {
                if (stopped || !isCurrent()) return
                val ms = now() - startedAt
                when (val step = FallbackPolicy.afterAttempt(reply.text, reply.error, index, providers.size)) {
                    FallbackPolicy.Step.Accept -> {
                        health.recordSuccess(provider, purpose)
                        val out = ChainOutcome.Accepted(provider, index, reply.text.orEmpty(), reply.language, ms)
                        listener.onAccepted(out)
                        onDone(out)
                    }

                    is FallbackPolicy.Step.TryNext -> {
                        if (step.parkThisProvider) health.park(provider, purpose, SafeError.summary(reply.error))
                        listener.onSwitch(provider, providers[index + 1], step, reply.error, ms)
                        next(index + 1)
                    }

                    is FallbackPolicy.Step.Fail -> {
                        if (step.parkThisProvider) health.park(provider, purpose, SafeError.summary(reply.error))
                        val out = ChainOutcome.Failed(provider, index, reply.error, ms, step.parkThisProvider, timedOut)
                        listener.onFailed(out)
                        onDone(out)
                    }
                }
            }

            val t = timer
            if (t != null && attemptTimeoutMs > 0) {
                timeout =
                    t.schedule(attemptTimeoutMs) {
                        if (settled.compareAndSet(false, true)) {
                            inFlight?.cancel()
                            evaluate(Reply(null, "Timed out after ${attemptTimeoutMs / 1000}s"), timedOut = true)
                        }
                    }
            }
            val call =
                try {
                    attempt.run(provider, index) { reply ->
                        if (settled.compareAndSet(false, true)) {
                            timeout?.cancel()
                            post { evaluate(reply, timedOut = false) }
                        }
                    }
                } catch (e: Exception) {
                    // A request that cannot even be built (an address the
                    // client rejects) is a failed attempt, not a crash of the
                    // service: the next provider gets its turn.
                    if (settled.compareAndSet(false, true)) {
                        timeout?.cancel()
                        post { evaluate(Reply(null, "request could not be built (${e.javaClass.simpleName})"), timedOut = false) }
                    }
                    null
                }
            // A transport that answered synchronously has already moved on.
            if (gen == generation) inFlight = call
        }
    }

    companion object {
        /** Chain order minus health-paused providers, minus anything without a key or a URL. */
        fun usable(
            prefs: SharedPreferences,
            purpose: ProviderConfig.Purpose,
            hasKey: (Provider) -> Boolean,
        ): List<Provider> {
            val ordered =
                if (purpose == ProviderConfig.Purpose.STT) ProviderHealth.sttChain(prefs) else ProviderHealth.chatChain(prefs)
            return ordered.filter(hasKey).filter { ProviderConfig.isReady(prefs, purpose, it) }
        }
    }
}

fun ProviderChain.runStt(
    transport: SttTransport,
    audio: WavAudio,
    language: String?,
    vocabulary: List<String>,
    onDone: (ChainOutcome) -> Unit,
): Cancellable = start(onDone) { p, _, cb -> transport.transcribe(p, audio, language, vocabulary, cb) }

fun ProviderChain.runCleanup(
    transport: ChatTransport,
    request: CleanupRequest,
    onDone: (ChainOutcome) -> Unit,
): Cancellable = start(onDone) { p, _, cb -> transport.cleanup(p, request, cb) }

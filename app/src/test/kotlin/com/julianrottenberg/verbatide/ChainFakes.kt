package com.julianrottenberg.verbatide

/*
 * Fakes for the provider chain seams, shared by ProviderChainTest and
 * DictationPipelineTest.
 */

class FakeHealth : HealthStore {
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
class ManualStt : SttTransport, ChatTransport {
    class Pending(
        val provider: Provider,
        val onResult: (Reply) -> Unit,
        val request: CleanupRequest? = null,
    ) {
        var cancelled = false
    }

    val calls = mutableListOf<Pending>()

    private fun record(
        provider: Provider,
        onResult: (Reply) -> Unit,
        request: CleanupRequest? = null,
    ): Cancellable {
        val p = Pending(provider, onResult, request)
        calls += p
        return Cancellable { p.cancelled = true }
    }

    override fun transcribe(
        provider: Provider,
        audio: WavAudio,
        language: String?,
        vocabulary: List<String>,
        onResult: (Reply) -> Unit,
    ) = record(provider, onResult)

    override fun cleanup(
        provider: Provider,
        request: CleanupRequest,
        onResult: (Reply) -> Unit,
    ) = record(provider, onResult, request)

    fun providers() = calls.map { it.provider }
}

class FakeTimer : AttemptTimer {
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

/** `Context.getString` stand-in: the resource name, then the arguments, e.g. `service_timeout(Mistral,45)`. */
private val resourceNames: Map<Int, String> by lazy { R.string::class.java.fields.associate { it.getInt(null) to it.name } }

val NameStrings =
    UiStrings { id, args ->
        resourceNames.getValue(id) + if (args.isEmpty()) "" else args.joinToString(",", "(", ")")
    }

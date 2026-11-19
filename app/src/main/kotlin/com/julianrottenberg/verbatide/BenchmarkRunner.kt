package com.julianrottenberg.verbatide

import android.content.Context
import java.util.Locale

/**
 * Runs every configured provider against the same input, so "which one is
 * actually fastest for me" stops being guesswork.
 *
 * Input is the user's own audio, not a bundled clip: latency depends on their
 * voice, language, mic and length, and the cleanup stage depends on their prompt
 * and dictionary. A canned sample would measure the network and nothing else.
 *
 * Results are reported but deliberately NOT fed into [ProviderHealth]: a
 * benchmark never marks a provider dry or healthy, because it runs outside the
 * dictation path and a single failure there would otherwise pause a provider the
 * user needs.
 */
object BenchmarkRunner {
    /**
     * True while on-device models are being benchmarked. Each one is loaded
     * next to nothing else; dictation does not start meanwhile, so the
     * dictation engine cannot load a second large model beside it.
     */
    @Volatile
    var localRunning = false
        private set

    data class Sample(
        val stage: String,
        val provider: String,
        val model: String,
        val ms: Long,
        val ok: Boolean,
        val chars: Int = 0,
        val error: String = "",
        /**
         * True when the provider has a key but sits outside the active chain.
         * It is benchmarked on request and still never used for dictation.
         */
        val offChain: Boolean = false,
    )

    data class Report(
        val audioMs: Int,
        val textChars: Int,
        val samples: List<Sample>,
    ) {
        fun asText(ctx: Context): String {
            val b = StringBuilder()
            val seconds = String.format(Locale.US, "%.1f", audioMs / 1000.0)
            b.append(ctx.getString(R.string.benchmark_report_header, seconds, textChars)).append('\n')
            for (stage in listOf("Transcription", "Cleanup")) {
                val rows = samples.filter { it.stage == stage }
                if (rows.isEmpty()) continue
                val stageName =
                    if (stage == "Transcription") R.string.benchmark_stage_transcription else R.string.benchmark_stage_cleanup
                b.append('\n').append(ctx.getString(stageName)).append('\n')
                rows.sortedBy { if (it.ok) it.ms else Long.MAX_VALUE }.forEach { s ->
                    val status =
                        if (s.ok) {
                            String.format(Locale.US, "%.1fs", s.ms / 1000.0)
                        } else {
                            "-"
                        }
                    b
                        .append("  ")
                        .append(s.provider)
                        .append(" · ")
                        .append(s.model)
                    if (s.offChain) b.append(" · ").append(ctx.getString(R.string.benchmark_report_not_in_chain))
                    b
                        .append(" · ")
                        .append(status)
                    if (s.ok && s.chars > 0) b.append(" · ").append(ctx.getString(R.string.benchmark_report_chars, s.chars))
                    if (!s.ok) b.append(" · ").append(SecurePrefs.redact(s.error).take(90))
                    b.append('\n')
                }
            }
            return b.toString().trimEnd()
        }

        /** Fastest successful provider on a stage, or null when every one failed. */
        fun fastest(stage: String): Sample? = samples.filter { it.stage == stage && it.ok }.minByOrNull { it.ms }
    }

    /**
     * Providers a benchmark should try: every one in the chain that has a key,
     * then every other eligible provider that has a key and is ready. Off-chain
     * entries are tested on request; they never reach the dictation path.
     */
    fun candidates(
        chain: List<Provider>,
        eligible: List<Provider>,
        hasKey: (Provider) -> Boolean,
        ready: (Provider) -> Boolean,
    ): List<Provider> {
        val inChain = chain.filter { hasKey(it) }
        val offChain = eligible.filter { it !in chain && hasKey(it) && ready(it) }
        return (inChain + offChain).distinct()
    }

    /**
     * Blocking on purpose: the caller owns the background thread and the progress
     * callbacks, so this object stays testable and holds no handler.
     */
    fun run(
        ctx: Context,
        wav: ByteArray,
        rawText: String,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean,
    ): Report {
        val prefs = AppPrefs.of(ctx)
        val language = prefs.getString(AppPrefs.KEY_STT_LANGUAGE, "auto")?.takeIf { it != "auto" }
        val vocabulary = DictionaryManager.outputTerms(ctx)
        val audioMs = ((wav.size - 44).coerceAtLeast(0) / 32)
        val out = ArrayList<Sample>()
        val sttChain = ProviderHealth.sttChain(prefs)
        val sttCandidates =
            candidates(
                chain = sttChain,
                eligible = ProviderConfig.sttProviders,
                hasKey = { SecurePrefs.getSttApiKey(ctx, it).isNotBlank() },
                ready = { ProviderConfig.isReady(prefs, ProviderConfig.Purpose.STT, it) },
            )
        for (p in sttCandidates) {
            if (isCancelled()) {
                abortAll()
                break
            }
            val model = ProviderConfig.sttModelFor(prefs, p)
            onProgress(ctx.getString(R.string.benchmark_progress_transcribing, p.displayName))
            out += transcribeOne(ctx, wav, language, vocabulary, p, model, offChain = p !in sttChain)
        }
        if (!isCancelled()) out += localSamples(ctx, wav, onProgress, isCancelled)
        if (rawText.isNotBlank() && !isCancelled()) {
            val prompt = CleanupLevel.promptFor(prefs)
            val reasoning = PostProcessor.Reasoning.fromKey(prefs.getString(AppPrefs.KEY_REASONING, "off"))
            val chatChain = ProviderHealth.chatChain(prefs)
            val chatCandidates =
                candidates(
                    chain = chatChain,
                    eligible = ProviderConfig.chatProviders,
                    hasKey = { SecurePrefs.getChatApiKey(ctx, it).isNotBlank() },
                    ready = { ProviderConfig.isReady(prefs, ProviderConfig.Purpose.CHAT, it) },
                )
            for (p in chatCandidates) {
                if (isCancelled()) {
                    abortAll()
                    break
                }
                val model = ProviderConfig.chatModelFor(prefs, p)
                onProgress(ctx.getString(R.string.benchmark_progress_cleaning, p.displayName))
                out += cleanupOne(ctx, rawText, prompt, reasoning, language, p, model, offChain = p !in chatChain)
            }
        }
        abortAll()
        return Report(audioMs, rawText.length, out)
    }

    /**
     * The benchmark owns its in-flight calls. The old global cancel slots are
     * gone: a dictation running next to a benchmark must never abort this run,
     * and this run must never abort a dictation.
     */
    private val inFlight = java.util.Collections.synchronizedSet(HashSet<okhttp3.Call>())

    /** The benchmark's own fal.ai jobs; the global FalTranscriber.cancel() would also kill a live dictation. */
    private val falJobs = java.util.Collections.synchronizedSet(HashSet<FalTranscriber.FalJob>())

    private fun abortAll() {
        synchronized(inFlight) {
            inFlight.forEach { runCatching { it.cancel() } }
            inFlight.clear()
        }
        synchronized(falJobs) {
            falJobs.forEach { it.cancel() }
            falJobs.clear()
        }
    }

    /**
     * Every model that is actually installed on the phone. These are the ones
     * the benchmark can compare without a network call, so they belong in the
     * same table as the cloud providers.
     */
    private fun localSamples(
        ctx: Context,
        wav: ByteArray,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean,
    ): List<Sample> {
        val samples = pcm16ToFloat(wav)
        if (samples.isEmpty()) return emptyList()
        val out = ArrayList<Sample>()
        // Each model is loaded on its own below; the dictation engine's model
        // is released first so two large models are never in memory together.
        // The next dictation loads it again.
        localRunning = true
        try {
            LocalEngine.release()
            localModels(ctx, samples, out, onProgress, isCancelled)
        } finally {
            localRunning = false
        }
        return out
    }

    private fun localModels(
        ctx: Context,
        samples: FloatArray,
        out: MutableList<Sample>,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        for (name in LocalTranscriber.availableModels(ctx).sorted()) {
            if (isCancelled()) break
            onProgress(ctx.getString(R.string.benchmark_progress_transcribing_local, name))
            val started = System.currentTimeMillis()
            val transcriber = LocalTranscriber.create(ctx, name)
            if (transcriber == null) {
                out +=
                    Sample(
                        stage = "Transcription",
                        provider = "On-device",
                        model = name,
                        ms = System.currentTimeMillis() - started,
                        ok = false,
                        error = ctx.getString(R.string.benchmark_error_model_load),
                    )
                continue
            }
            out +=
                try {
                    val text = transcriber.transcribe(samples, 16_000)
                    val ok = text.isNotBlank()
                    Sample(
                        stage = "Transcription",
                        provider = "On-device",
                        model = name,
                        ms = System.currentTimeMillis() - started,
                        ok = ok,
                        chars = text.length,
                        error = if (ok) "" else ctx.getString(R.string.benchmark_error_empty_transcript),
                    )
                } catch (e: Exception) {
                    Sample(
                        stage = "Transcription",
                        provider = "On-device",
                        model = name,
                        ms = System.currentTimeMillis() - started,
                        ok = false,
                        error = e.message ?: ctx.getString(R.string.benchmark_error_local),
                    )
                } finally {
                    transcriber.release()
                }
        }
    }

    /** 16-bit little-endian PCM after the 44-byte WAV header, as sherpa expects. */
    private fun pcm16ToFloat(wav: ByteArray): FloatArray {
        val start = 44.coerceAtMost(wav.size)
        val count = (wav.size - start) / 2
        val out = FloatArray(count)
        for (i in 0 until count) {
            val lo = wav[start + i * 2].toInt() and 0xFF
            val hi = wav[start + i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort().toFloat() / 32768f
        }
        return out
    }

    private fun transcribeOne(
        ctx: Context,
        wav: ByteArray,
        language: String?,
        vocabulary: List<String>,
        provider: Provider,
        model: String,
        offChain: Boolean = false,
    ): Sample {
        var sample: Sample? = null
        val audio = WavAudio.fromWav(wav)
        val lock = Object()
        val started = System.currentTimeMillis()
        val settle = { ok: Boolean, text: String?, error: String? ->
            synchronized(lock) {
                if (sample == null) {
                    sample =
                        Sample(
                            "Transcription",
                            provider.displayName,
                            model,
                            System.currentTimeMillis() - started,
                            ok,
                            text?.length ?: 0,
                            error ?: "",
                            offChain = offChain,
                        )
                    lock.notifyAll()
                }
            }
        }
        val prefs = AppPrefs.of(ctx)
        when (provider) {
            Provider.FAL -> {
                falJobs +=
                    FalTranscriber.transcribe(audio, SecurePrefs.getSttApiKey(ctx, provider), language) { r ->
                        val ok = !r.text.isNullOrBlank() && r.error == null
                        settle(ok, r.text, r.error ?: if (ok) null else ctx.getString(R.string.benchmark_error_empty_transcript))
                    }
            }

            else -> {
                inFlight +=
                    TranscriberClient.transcribe(
                        audio = audio,
                        apiKey = SecurePrefs.getSttApiKey(ctx, provider),
                        sttUrl = ProviderConfig.sttUrlFor(prefs, provider),
                        sttModel = model,
                        language = language,
                        vocabulary = vocabulary,
                    ) { r ->
                        val ok = !r.text.isNullOrBlank() && r.error == null
                        settle(ok, r.text, r.error ?: if (ok) null else ctx.getString(R.string.benchmark_error_empty_transcript))
                    }
            }
        }
        // The clients have internal timeouts, but a wedged socket should not hang
        // the whole benchmark: budget + slack, then report a timeout and move on.
        val deadline = System.currentTimeMillis() + TranscriberClient.budgetMs(audio) + 20_000L
        synchronized(lock) {
            while (sample == null && System.currentTimeMillis() < deadline) {
                try {
                    lock.wait(500)
                } catch (_: InterruptedException) {
                    break
                }
            }
            return sample ?: Sample("Transcription", provider.displayName, model, deadline - started, false, 0, ctx.getString(R.string.benchmark_error_timeout), offChain)
        }
    }

    private fun cleanupOne(
        ctx: Context,
        text: String,
        prompt: String,
        reasoning: PostProcessor.Reasoning,
        language: String?,
        provider: Provider,
        model: String,
        offChain: Boolean = false,
    ): Sample {
        val prefs = AppPrefs.of(ctx)
        var sample: Sample? = null
        val lock = Object()
        val started = System.currentTimeMillis()
        inFlight +=
            PostProcessor.process(
                text = text,
                prompt = prompt,
                apiKey = SecurePrefs.getChatApiKey(ctx, provider),
                chatUrl = ProviderConfig.chatUrlFor(prefs, provider),
                chatModel = model,
                reasoning = reasoning,
                languageHint = language,
                keepTerms = DictionaryManager.outputTerms(ctx),
                toneInstruction = "",
            ) { r ->
                synchronized(lock) {
                    if (sample == null) {
                        val ok = !r.text.isNullOrBlank()
                        sample =
                            Sample(
                                "Cleanup",
                                provider.displayName,
                                model,
                                System.currentTimeMillis() - started,
                                ok,
                                r.text?.length ?: 0,
                                r.error ?: if (ok) "" else ctx.getString(R.string.benchmark_error_empty_response),
                                offChain = offChain,
                            )
                        lock.notifyAll()
                    }
                }
            }
        val deadline = System.currentTimeMillis() + 120_000L
        synchronized(lock) {
            while (sample == null && System.currentTimeMillis() < deadline) {
                try {
                    lock.wait(500)
                } catch (_: InterruptedException) {
                    break
                }
            }
            return sample ?: Sample("Cleanup", provider.displayName, model, deadline - started, false, 0, ctx.getString(R.string.benchmark_error_timeout), offChain)
        }
    }
}

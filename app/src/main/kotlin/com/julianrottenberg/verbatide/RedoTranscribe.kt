package com.julianrottenberg.verbatide

import android.content.Context
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Re-runs transcription on the audio kept by [RecordingStore].
 *
 * The point is the dictation that came back as mush: the model misheard, or the
 * wrong provider was used because the primary was out of quota. Without the
 * audio the only fix was to say it again; with it, the same bytes go through the
 * whole provider chain again and the entry's text is replaced in place.
 *
 * Mirrors [RedoCleanup]: same chain rule (primary, backups, health-paused last),
 * same quota-vs-hiccup distinction, no UI, one callback.
 */
object RedoTranscribe {
    data class Outcome(
        val text: String?,
        val error: String?,
        val language: String? = null,
        val provider: String = "",
        val model: String = "",
        val elapsedMs: Long = 0,
    )

    /** Starts the redo; the handle stops it (the History screen went away). */
    fun run(
        ctx: Context,
        wav: ByteArray,
        done: (Outcome) -> Unit,
    ): RedoHandle {
        val handle = RedoHandle()
        val prefs = AppPrefs.of(ctx)
        // The same post-processing as live dictation, so a redo doesn't change
        // what the entry means: dictionary replacements, then inline voice
        // commands ("new paragraph" inside a sentence).
        val commandsOn = prefs.getBoolean(VoiceCommands.KEY_ENABLED, VoiceCommands.DEF_ENABLED)
        val processor = TranscriptProcessor(ctx.uiStrings()) { DictionaryManager.applyReplacements(ctx, it) }
        val onDone: (Outcome) -> Unit = { o ->
            done(o.text?.let { o.copy(text = processor.redoText(it, commandsOn)) } ?: o)
        }
        // Same engine and the same fail-closed rule as live dictation: in
        // on-device mode a kept recording is re-transcribed on the phone, and
        // only goes to the cloud if the user allowed that fallback.
        if (prefs.getBoolean(AppPrefs.KEY_USE_LOCAL, true)) {
            Workers.run("verbatide-redo") { runLocal(ctx, wav, handle, onDone) }
            return handle
        }
        runCloud(ctx, WavAudio.fromWav(wav), handle, onDone)
        return handle
    }

    private fun runLocal(
        ctx: Context,
        wav: ByteArray,
        handle: RedoHandle,
        onDone: (Outcome) -> Unit,
    ) {
        val prefs = AppPrefs.of(ctx)
        val started = System.currentTimeMillis()
        if (!LocalEngine.ensureLoaded(ctx)) {
            if (prefs.getBoolean(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, false)) {
                runCloud(ctx, WavAudio.fromWav(wav), handle, onDone)
            } else {
                onDone(Outcome(null, ctx.getString(R.string.service_local_missing)))
            }
            return
        }
        val pcm = if (wav.size > WAV_HEADER) wav.copyOfRange(WAV_HEADER, wav.size) else ByteArray(0)
        val text = runCatching { LocalEngine.transcribe(pcm) { handle.wanted } }.getOrNull()
        if (!handle.wanted) return
        val model = LocalEngine.loadedModel.ifBlank { LocalTranscriber.resolveModel(ctx) }
        onDone(
            Outcome(
                text = text?.takeIf { it.isNotBlank() },
                error = if (text.isNullOrBlank()) ctx.getString(R.string.service_no_speech) else null,
                provider = "on-device",
                model = model,
                elapsedMs = System.currentTimeMillis() - started,
            ),
        )
    }

    private const val WAV_HEADER = 44

    private fun runCloud(
        ctx: Context,
        audio: WavAudio,
        handle: RedoHandle,
        onDone: (Outcome) -> Unit,
    ) {
        if (!handle.wanted) return
        val prefs = AppPrefs.of(ctx)
        val chain = ProviderChain.usable(prefs, ProviderConfig.Purpose.STT) { SecurePrefs.getSttApiKey(ctx, it).isNotBlank() }
        if (chain.isEmpty()) {
            onDone(Outcome(null, ctx.getString(R.string.redo_no_stt_provider)))
            return
        }
        val pinned = prefs.getString(AppPrefs.KEY_STT_LANGUAGE, "auto")?.takeIf { it != "auto" }
        val logFailure = { p: Provider, error: String? -> LogStore.add("redo", "Re-transcribe ${p.displayName} failed: ${SafeError.summary(error)}") }
        val listener =
            object : ChainListener {
                override fun onSwitch(from: Provider, to: Provider, step: FallbackPolicy.Step.TryNext, error: String?, ms: Long) =
                    logFailure(from, error)

                override fun onAccepted(outcome: ChainOutcome.Accepted) =
                    LogStore.add(
                        "redo",
                        "Re-transcribed with ${outcome.provider.displayName} in ${outcome.ms}ms, ${outcome.text.length} chars",
                    )

                override fun onFailed(outcome: ChainOutcome.Failed) = logFailure(outcome.provider, outcome.error)
            }
        handle.chain =
            ProviderChain(ProviderConfig.Purpose.STT, chain, PrefsHealthStore(prefs), listener = listener)
            .runStt(CloudSttTransport(ctx), audio, pinned, DictionaryManager.outputTerms(ctx)) { o ->
                val model = ProviderConfig.sttModelFor(prefs, o.provider())
                onDone(
                    when (o) {
                        is ChainOutcome.Accepted -> Outcome(o.text, null, o.language ?: pinned, o.provider.name.lowercase(), model, o.ms)
                        is ChainOutcome.Failed -> Outcome(null, FailureText.forUser(o.error, ctx.uiStrings()), null, o.provider.name.lowercase(), model, o.ms)
                    },
                )
            }
    }

    private fun ChainOutcome.provider(): Provider =
        when (this) {
            is ChainOutcome.Accepted -> provider
            is ChainOutcome.Failed -> provider
        }

    /** Coroutine adapter for non-View callers, such as the Compose history screen. */
    suspend fun runAsync(
        ctx: Context,
        wav: ByteArray,
    ): Outcome =
        suspendCancellableCoroutine { continuation ->
            val handle =
                run(ctx, wav) { outcome ->
                    if (continuation.isActive) continuation.resume(outcome)
                }
            // Leaving History cancels the upload, the provider chain or the
            // on-device decode instead of letting it run with nobody waiting.
            continuation.invokeOnCancellation { handle.cancel() }
        }
}

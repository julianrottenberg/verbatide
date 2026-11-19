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

    fun run(
        ctx: Context,
        wav: ByteArray,
        done: (Outcome) -> Unit,
    ) {
        val prefs = ctx.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
        // The same post-processing as live dictation, so a redo doesn't change
        // what the entry means: dictionary replacements, then inline voice
        // commands ("new paragraph" inside a sentence).
        val commandsOn = prefs.getBoolean(VoiceCommands.KEY_ENABLED, VoiceCommands.DEF_ENABLED)
        val onDone: (Outcome) -> Unit = { o ->
            done(
                o.text?.let { o.copy(text = VoiceCommands.inlineIfEnabled(commandsOn, DictionaryManager.applyReplacements(ctx, it))) } ?: o,
            )
        }
        // Same engine and the same fail-closed rule as live dictation: in
        // on-device mode a kept recording is re-transcribed on the phone, and
        // only goes to the cloud if the user allowed that fallback.
        if (prefs.getBoolean("use_local", true)) {
            Thread({ runLocal(ctx, wav, onDone) }, "verbatide-redo").start()
            return
        }
        runCloud(ctx, wav, onDone)
    }

    private fun runLocal(
        ctx: Context,
        wav: ByteArray,
        onDone: (Outcome) -> Unit,
    ) {
        val prefs = ctx.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
        val started = System.currentTimeMillis()
        if (!LocalEngine.ensureLoaded(ctx)) {
            if (prefs.getBoolean(WhisperAccessibilityService.KEY_LOCAL_CLOUD_FALLBACK, false)) {
                runCloud(ctx, wav, onDone)
            } else {
                onDone(Outcome(null, "The on-device model isn't ready, and nothing was sent"))
            }
            return
        }
        val pcm = if (wav.size > WAV_HEADER) wav.copyOfRange(WAV_HEADER, wav.size) else ByteArray(0)
        val text = runCatching { LocalEngine.transcribe(pcm) }.getOrNull()
        val model = prefs.getString("model_name", "").orEmpty()
        onDone(
            Outcome(
                text = text?.takeIf { it.isNotBlank() },
                error = if (text.isNullOrBlank()) "No speech detected on this phone" else null,
                provider = "on-device",
                model = model,
                elapsedMs = System.currentTimeMillis() - started,
            ),
        )
    }

    private const val WAV_HEADER = 44

    private fun runCloud(
        ctx: Context,
        wav: ByteArray,
        onDone: (Outcome) -> Unit,
    ) {
        val prefs = ctx.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
        val chain =
            ProviderHealth
                .sttChain(prefs)
                .filter { SecurePrefs.getSttApiKey(ctx, it).isNotBlank() }
                .filter { ProviderConfig.isReady(prefs, ProviderConfig.Purpose.STT, it) }
        if (chain.isEmpty()) {
            onDone(Outcome(null, "No transcription provider with a key"))
            return
        }
        val pinned = prefs.getString("stt_language", "auto")?.takeIf { it != "auto" }
        val vocabulary = DictionaryManager.outputTerms(ctx)
        attempt(ctx, chain, 0, wav, pinned, vocabulary, onDone)
    }

    /** Coroutine adapter for non-View callers, such as the Compose history screen. */
    suspend fun runAsync(
        ctx: Context,
        wav: ByteArray,
    ): Outcome =
        suspendCancellableCoroutine { continuation ->
            run(ctx, wav) { outcome ->
                if (continuation.isActive) continuation.resume(outcome)
            }
        }

    private fun attempt(
        ctx: Context,
        chain: List<Provider>,
        index: Int,
        wav: ByteArray,
        language: String?,
        vocabulary: List<String>,
        onDone: (Outcome) -> Unit,
    ) {
        val prefs = ctx.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
        val provider =
            chain.getOrNull(index) ?: run {
                onDone(Outcome(null, "Every transcription provider failed"))
                return
            }
        val model = ProviderConfig.sttModelFor(prefs, provider)
        val startedAt = System.currentTimeMillis()
        val apiKey = SecurePrefs.getSttApiKey(ctx, provider)
        val deliver: (String?, String?, String?) -> Unit = cb@{ text, detected, error ->
            val ms = System.currentTimeMillis() - startedAt
            if (!text.isNullOrBlank() && error == null) {
                ProviderHealth.clear(prefs, provider, ProviderConfig.Purpose.STT)
                ProviderHealth.markOk(prefs, provider, ProviderConfig.Purpose.STT)
                LogStore.add(
                    "redo",
                    "Re-transcribed with ${provider.displayName} in ${ms}ms, ${text.length} chars",
                )
                onDone(Outcome(text, null, detected ?: language, provider.name.lowercase(), model, ms))
            } else {
                val reason = error ?: "empty transcript"
                val failure = ProviderHealth.classify(reason)
                LogStore.add("redo", "Re-transcribe ${provider.displayName} failed: ${SafeError.summary(reason)}")
                if (failure != ProviderHealth.Failure.OTHER) {
                    ProviderHealth.block(prefs, provider, ProviderConfig.Purpose.STT, reason)
                    if (index + 1 < chain.size) {
                        attempt(ctx, chain, index + 1, wav, language, vocabulary, onDone)
                        return@cb
                    }
                }
                onDone(Outcome(null, reason, null, provider.name.lowercase(), model, ms))
            }
        }
        when (provider) {
            Provider.FAL -> {
                FalTranscriber.transcribe(wav, apiKey, language) { r ->
                    deliver(r.text, r.language, r.error)
                }
            }

            else -> {
                TranscriberClient.transcribe(
                    wavData = wav,
                    apiKey = apiKey,
                    sttUrl = ProviderConfig.sttUrlFor(prefs, provider),
                    sttModel = model,
                    language = language,
                    vocabulary = vocabulary,
                ) { r ->
                    deliver(r.text, r.language, r.error)
                }
            }
        }
    }
}

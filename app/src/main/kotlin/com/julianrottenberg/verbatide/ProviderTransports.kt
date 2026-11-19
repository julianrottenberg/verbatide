package com.julianrottenberg.verbatide

import android.content.Context

private val NOTHING = Cancellable {}

/** Production [SttTransport]: fal.ai's queue for [Provider.FAL], the OpenAI-style endpoint for the rest. */
class CloudSttTransport(
    private val ctx: Context,
) : SttTransport {
    override fun transcribe(
        provider: Provider,
        wav: ByteArray,
        language: String?,
        vocabulary: List<String>,
        onResult: (Reply) -> Unit,
    ): Cancellable {
        val prefs = ctx.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
        val apiKey = SecurePrefs.getSttApiKey(ctx, provider)
        if (provider == Provider.FAL) {
            val job = FalTranscriber.transcribe(wav, apiKey, language) { r -> onResult(Reply(r.text, r.error, r.language)) }
            return Cancellable { job.cancel() }
        }
        val call =
            TranscriberClient.transcribe(
                wavData = wav,
                apiKey = apiKey,
                sttUrl = ProviderConfig.sttUrlFor(prefs, provider),
                sttModel = ProviderConfig.sttModelFor(prefs, provider),
                language = language,
                vocabulary = vocabulary,
            ) { r -> onResult(Reply(r.text, r.error, r.language)) }
        return call?.let { c -> Cancellable { c.cancel() } } ?: NOTHING
    }
}

/** Production [ChatTransport] over [PostProcessor.process]. */
class CloudChatTransport(
    private val ctx: Context,
) : ChatTransport {
    override fun cleanup(
        provider: Provider,
        request: CleanupRequest,
        onResult: (Reply) -> Unit,
    ): Cancellable {
        val prefs = ctx.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
        val call =
            PostProcessor.process(
                text = request.text,
                prompt = request.prompt,
                apiKey = SecurePrefs.getChatApiKey(ctx, provider),
                chatUrl = ProviderConfig.chatUrlFor(prefs, provider),
                chatModel = ProviderConfig.chatModelFor(prefs, provider),
                reasoning = request.reasoning,
                languageHint = request.languageHint,
                keepTerms = request.keepTerms,
                toneInstruction = request.toneInstruction,
            ) { r -> onResult(Reply(r.text, r.error)) }
        return call?.let { c -> Cancellable { c.cancel() } } ?: NOTHING
    }
}

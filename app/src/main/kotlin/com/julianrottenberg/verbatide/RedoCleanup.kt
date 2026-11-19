package com.julianrottenberg.verbatide

import android.content.Context
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Re-runs only the cleanup stage on text that is already transcribed.
 *
 * This is what makes "cleanup failed / cleanup was mediocre" recoverable from the
 * history screen: the raw STT text is stored with every cleaned entry, so a better
 * provider, model or prompt can be tried without recording the dictation again.
 *
 * Mirrors the service's chain rule (primary first, then the configured backups,
 * health-paused providers last) but stays independent of the accessibility
 * service: no UI, no injection, one callback.
 */
object RedoCleanup {
    data class Outcome(
        val text: String?,
        val error: String?,
        val provider: String = "",
        val model: String = "",
        val reasoning: String = "",
        val elapsedMs: Long = 0,
    )

    /** Starts the redo; the handle stops it (the History screen went away). */
    fun run(
        ctx: Context,
        text: String,
        onDone: (Outcome) -> Unit,
    ): RedoHandle {
        val handle = RedoHandle()
        // Same limit as live dictation. The request would be cut at the cap
        // and the entry replaced with a cleaned copy of only its beginning.
        if (text.length > PostProcessor.MAX_INPUT_CHARS) {
            onDone(Outcome(null, ctx.getString(R.string.redo_too_long, PostProcessor.MAX_INPUT_CHARS)))
            return handle
        }
        val prefs = AppPrefs.of(ctx)
        val chain = ProviderChain.usable(prefs, ProviderConfig.Purpose.CHAT) { SecurePrefs.getChatApiKey(ctx, it).isNotBlank() }
        if (chain.isEmpty()) {
            onDone(Outcome(null, ctx.getString(R.string.redo_no_cleanup_provider)))
            return handle
        }
        val reasoning = PostProcessor.Reasoning.fromKey(prefs.getString(AppPrefs.KEY_REASONING, "off"))
        val request =
            CleanupRequest(
                text = text,
                prompt = CleanupLevel.promptFor(prefs),
                reasoning = reasoning,
                languageHint = prefs.getString(AppPrefs.KEY_STT_LANGUAGE, "auto")?.takeIf { it != "auto" },
                keepTerms = DictionaryManager.outputTerms(ctx),
                toneInstruction = "",
            )
        handle.chain =
            ProviderChain(ProviderConfig.Purpose.CHAT, chain, PrefsHealthStore(prefs))
            .runCleanup(CloudChatTransport(ctx), request) { o ->
                onDone(
                    when (o) {
                        is ChainOutcome.Accepted ->
                            Outcome(
                                text = o.text,
                                error = null,
                                provider = o.provider.name.lowercase(),
                                model = ProviderConfig.chatModelFor(prefs, o.provider),
                                reasoning =
                                    if (reasoning == PostProcessor.Reasoning.DEFAULT || reasoning == PostProcessor.Reasoning.AUTO) "" else reasoning.key,
                                elapsedMs = o.ms,
                            )

                        is ChainOutcome.Failed ->
                            Outcome(null, FailureText.forUser(o.error, ctx.uiStrings()), o.provider.name.lowercase(), ProviderConfig.chatModelFor(prefs, o.provider))
                    },
                )
            }
        return handle
    }

    /** Coroutine adapter for non-View callers, such as the Compose history screen. */
    suspend fun runAsync(
        ctx: Context,
        text: String,
    ): Outcome =
        suspendCancellableCoroutine { continuation ->
            val handle =
                run(ctx, text) { outcome ->
                    if (continuation.isActive) continuation.resume(outcome)
                }
            continuation.invokeOnCancellation { handle.cancel() }
        }
}

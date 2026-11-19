package com.julianrottenberg.verbatide

/**
 * Live dictation's view of a chain run: diagnostic lines (status codes and
 * fixed descriptions only, via [SafeError]) and the "Trying X…" message.
 * [log] and [announce] are injected so the lines can be asserted in tests.
 */
class DictationListener(
    private val label: String,
    private val detail: (Provider) -> String,
    private val logAccepted: Boolean,
    private val log: (String) -> Unit,
    private val announce: (String) -> Unit,
    /**
     * Builds the spoken "trying the next provider" notice. The app passes a
     * localized version; the default keeps the class usable from plain tests.
     */
    private val switchNotice: (FallbackPolicy.Step.TryNext, String?, String, String) -> String = { step, error, from, to ->
        val why = if (step.parkThisProvider) "unavailable" else if (error == null) "returned nothing" else "failed"
        "$from $why. Trying $to…"
    },
) : ChainListener {
    override fun onAttempt(
        provider: Provider,
        index: Int,
        total: Int,
    ) = log("$label ${provider.displayName} attempt ${index + 1}/$total (${detail(provider)})")

    override fun onSwitch(
        from: Provider,
        to: Provider,
        step: FallbackPolicy.Step.TryNext,
        error: String?,
        ms: Long,
    ) {
        log("Switch: ${from.displayName} → ${to.displayName} (${step.reason}) after ${ms}ms: ${SafeError.summary(error)}")
        announce(switchNotice(step, error, from.displayName, to.displayName))
    }

    override fun onAccepted(outcome: ChainOutcome.Accepted) {
        if (!logAccepted) return
        val lang = outcome.language?.let { ", lang=$it" } ?: ""
        log("$label ${outcome.provider.displayName} OK in ${outcome.ms}ms, ${outcome.text.length} chars$lang")
    }

    override fun onFailed(outcome: ChainOutcome.Failed) =
        log("$label ${outcome.provider.displayName} failed in ${outcome.ms}ms: ${SafeError.summary(outcome.error)}")
}

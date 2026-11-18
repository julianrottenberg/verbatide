package com.julianrottenberg.verbatide

/**
 * What to do after one provider attempt, for transcription and cleanup alike.
 * Pure, so the rules the whole fallback chain depends on are unit-tested
 * instead of living inside callback code in the service.
 *
 *  - A usable answer is accepted.
 *  - An empty answer with no error moves to the next provider but never parks
 *    this one: silence in the room looks exactly like a provider that dropped
 *    the audio, and a 24 h block would punish a healthy provider.
 *  - A quota or key failure parks the provider (even the last one, so a dry
 *    account stops costing a doomed request per dictation) and moves on when
 *    there is a next provider.
 *  - Anything else (network, 5xx, timeouts) fails without parking: retrying the
 *    same audio elsewhere would double-bill for an outage that is often brief.
 */
object FallbackPolicy {
    sealed interface Step {
        data object Accept : Step

        data class TryNext(
            val parkThisProvider: Boolean,
            val reason: String,
        ) : Step

        data class Fail(
            val parkThisProvider: Boolean,
        ) : Step
    }

    fun afterAttempt(
        text: String?,
        error: String?,
        index: Int,
        chainSize: Int,
        classify: (String?) -> ProviderHealth.Failure = ProviderHealth::classify,
    ): Step {
        val hasNext = index + 1 < chainSize
        if (error == null && !text.isNullOrBlank()) return Step.Accept
        if (error == null) return if (hasNext) Step.TryNext(parkThisProvider = false, reason = "empty result") else Step.Fail(false)
        val failure = classify(error)
        if (failure == ProviderHealth.Failure.OTHER) return Step.Fail(false)
        return if (hasNext) Step.TryNext(parkThisProvider = true, reason = failure.name.lowercase()) else Step.Fail(true)
    }
}

package com.julianrottenberg.verbatide

/**
 * What to do after one provider attempt, for transcription and cleanup alike.
 * Pure, so the rules the whole fallback chain depends on are unit-tested
 * instead of living inside callback code in the service.
 *
 *  - A usable answer is accepted.
 *  - Any failure (empty result, HTTP 4xx/5xx, 429, network error, timeout)
 *    moves to the next provider when there is one.
 *  - Only a quota or key failure parks the provider for 24 h, even when it was
 *    the last one, so a dry account stops costing a doomed request per
 *    dictation. Anything else never parks: an outage is often brief and silence
 *    in the room looks exactly like a provider that dropped the audio.
 *  - With no next provider the attempt fails; the step says whether to park.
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
        val failure = if (error == null) ProviderHealth.Failure.OTHER else classify(error)
        val park = failure != ProviderHealth.Failure.OTHER
        if (!hasNext) return Step.Fail(park)
        val reason =
            when {
                error == null -> "empty result"
                park -> failure.name.lowercase()
                else -> "error"
            }
        return Step.TryNext(parkThisProvider = park, reason = reason)
    }
}

package com.julianrottenberg.verbatide

/**
 * History stores a failure as a short fixed English note ([SafeError.summary],
 * [TranscriptProcessor]): it is data, kept the same across languages and
 * app versions. This turns the known notes into the user's language when
 * they are shown; anything else (an older or unexpected note) is shown as
 * stored rather than hidden.
 */
object FailureText {
    /**
     * A provider's raw error or an exception message (English, often
     * technical) as a short reason in the user's language. The raw text
     * belongs in the diagnostic log, not on screen.
     */
    fun forUser(
        raw: String?,
        strings: UiStrings,
    ): String = describe(SafeError.summary(raw), strings)

    private val HTTP = Regex("""^HTTP (\d{3}) \(.*\)$""")
    private val GUARD = Regex("""^cleanup changed (\d+)% of words; kept your words$""")

    fun describe(
        note: String,
        strings: UiStrings,
    ): String {
        val n = note.trim()
        if (n.isEmpty()) return n
        n.removePrefix("cleanup failed: ").takeIf { it != n }?.let { return strings.get(R.string.failure_cleanup_failed, describe(it, strings)) }
        n.removePrefix("on-device error: ").takeIf { it != n }?.let { return strings.get(R.string.failure_local_error, it) }
        GUARD.find(n)?.let { return strings.get(R.string.failure_guard_kept_words, it.groupValues[1].toInt()) }
        HTTP.find(n)?.let { m ->
            val code = m.groupValues[1].toInt()
            val reason =
                when (code) {
                    400, 422 -> R.string.failure_http_rejected
                    401, 403 -> R.string.failure_http_key
                    402 -> R.string.failure_http_quota
                    404 -> R.string.failure_http_not_found
                    408 -> R.string.failure_timeout
                    413 -> R.string.failure_http_too_large
                    429 -> R.string.failure_http_rate
                    in 500..599 -> R.string.failure_http_provider
                    else -> R.string.failure_error
                }
            return strings.get(R.string.failure_http, code, strings.get(reason))
        }
        val res =
            when (n) {
                "empty result" -> R.string.failure_empty
                "timeout", "fal.ai request timed out" -> R.string.failure_timeout
                "no network" -> R.string.failure_no_network
                "response too large" -> R.string.failure_too_large_response
                "unreadable response" -> R.string.failure_unreadable
                "network error" -> R.string.failure_network
                "cancelled" -> R.string.failure_cancelled
                "error" -> R.string.failure_error
                "too long to clean up" -> R.string.failure_too_long
                "cleanup key missing" -> R.string.failure_no_cleanup_key
                "on-device model unloaded" -> R.string.failure_model_unloaded
                else -> return n
            }
        return strings.get(res)
    }
}

package com.julianrottenberg.verbatide

import java.util.Locale

/**
 * Turns a provider error into something safe to store.
 *
 * Error bodies are written by the provider (or by whoever runs a Custom
 * endpoint) and may echo the request: for cleanup that is the user's
 * transcript. SecurePrefs.redact removes keys, not content. Anything that is
 * persisted (diagnostic log, history entries, a provider's "paused" reason)
 * therefore keeps only the status code and a fixed description. The full,
 * redacted detail is shown briefly on screen and never written to disk.
 */
object SafeError {
    private val HTTP = Regex("""\bHTTP (\d{3})\b""")

    fun summary(error: String?): String {
        if (error.isNullOrBlank()) return "empty result"
        HTTP.find(error)?.groupValues?.get(1)?.toIntOrNull()?.let { code -> return "HTTP $code (${describe(code)})" }
        val e = error.lowercase(Locale.ROOT)
        return when {
            "timeout" in e || "timed out" in e -> "timeout"
            "unable to resolve host" in e || "unknownhost" in e || "no address associated" in e -> "no network"
            "larger than" in e -> "response too large"
            "invalid json" in e || "parse" in e -> "unreadable response"
            "connect" in e || "socket" in e || "reset" in e || "ssl" in e || "certificate" in e -> "network error"
            "canceled" in e || "cancelled" in e -> "cancelled"
            else -> "error"
        }
    }

    private fun describe(code: Int): String =
        when (code) {
            400 -> "request rejected"
            401, 403 -> "key rejected"
            402 -> "out of quota"
            404 -> "endpoint or model not found"
            408 -> "timeout"
            413 -> "audio too large"
            422 -> "request rejected"
            429 -> "rate limited"
            in 500..599 -> "provider error"
            else -> "error"
        }
}

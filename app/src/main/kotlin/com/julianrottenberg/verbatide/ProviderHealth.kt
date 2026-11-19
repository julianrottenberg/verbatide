package com.julianrottenberg.verbatide

import android.content.SharedPreferences

/**
 * Remembers which providers recently hit a hard wall — out of quota/credit or a
 * rejected key — so the next dictation can go straight to the backup provider
 * instead of paying the latency of a request that is certain to fail.
 *
 * Why local state instead of asking the provider: none of the supported
 * providers exposes a quota endpoint that a phone client could query cheaply
 * (Mistral's billing API needs an admin key). The only reliable signal is a
 * request coming back 402/401, so we learn from those and forget again after
 * [BLOCK_TTL_MS] — the daily usage check clears a block earlier as soon as the
 * primary works again.
 *
 * Blocks are per purpose as well as per provider: API keys are scoped per
 * purpose now, so a 401 on a broken STT key says nothing about the chat key of
 * the same provider (and the daily check only probes the chat endpoint — it
 * must not be able to pull a working provider out of the transcription chain).
 */
object ProviderHealth {
    const val BLOCK_TTL_MS = 24L * 60 * 60 * 1000

    private const val PREFIX = "provider_block_"
    private const val OK_PREFIX = "provider_ok_"

    enum class Failure { QUOTA, AUTH, OTHER }

    /** The failure that caused the current block. */
    data class Block(
        val reason: String,
        val at: Long,
    )

    /**
     * Whether a provider is worth trying for [purpose]. Expired entries are
     * dropped lazily so a stale block can never outlive its TTL because nothing
     * wrote to prefs.
     */
    fun blocked(
        prefs: SharedPreferences,
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        now: Long = System.currentTimeMillis(),
    ): Block? {
        val raw = prefs.getString(key(provider, purpose), null) ?: return null
        val at = raw.substringBefore('|').toLongOrNull()
        if (at == null || now - at > BLOCK_TTL_MS) {
            prefs.edit().remove(key(provider, purpose)).apply()
            return null
        }
        return Block(raw.substringAfter('|', ""), at)
    }

    fun isBlocked(
        prefs: SharedPreferences,
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        now: Long = System.currentTimeMillis(),
    ): Boolean = blocked(prefs, provider, purpose, now) != null

    fun block(
        prefs: SharedPreferences,
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        reason: String,
        now: Long = System.currentTimeMillis(),
    ) {
        // Persisted for 24 h and shown in Settings — never store a raw body that
        // might echo a credential.
        val safe = SecurePrefs.redact(reason).take(200)
        prefs
            .edit()
            .putString(key(provider, purpose), "$now|$safe")
            .apply()
    }

    /** No-op when the provider was healthy, so the common path writes nothing. */
    fun clear(
        prefs: SharedPreferences,
        provider: Provider,
        purpose: ProviderConfig.Purpose,
    ) {
        if (prefs.contains(key(provider, purpose))) prefs.edit().remove(key(provider, purpose)).apply()
    }

    /**
     * Which failures justify switching providers mid-dictation.
     *
     * Deliberately conservative: 429 (rate limit) and 5xx are transient and a
     * 24 h block would be wrong, so they stay [Failure.OTHER] and the caller
     * just surfaces the error. An HTML body is a CDN/WAF interstitial, not a
     * provider verdict — a Cloudflare 403 page must not park the provider.
     */
    fun classify(error: String?): Failure {
        val e = error?.lowercase().orEmpty().trim()
        if (e.isEmpty()) return Failure.OTHER
        if (e.contains("<html") || e.contains("<!doctype")) return Failure.OTHER
        // A server error is a server error, whatever its body mentions: a 503
        // page that talks about "credit" or "billing" must not park a working
        // account for a day.
        if (Regex("""\bhttp\s*5\d\d\b""").containsMatchIn(e)) return Failure.OTHER
        // A rate limit is temporary, even when its message links to billing or
        // talks about a per-minute quota (Groq's does). Only OpenAI-style
        // "insufficient_quota" means the account is empty.
        val rateLimited =
            Regex("""\b429\b""").containsMatchIn(e) || e.contains("rate limit") || e.contains("rate_limit") || e.contains("too many requests")
        if (rateLimited && !e.contains("insufficient_quota")) return Failure.OTHER
        // Match real status codes, not digits inside ids ("14032", "4031 ms").
        val http402 = Regex("""\b402\b""").containsMatchIn(e)
        val http401or403 = Regex("""\b40[13]\b""").containsMatchIn(e)
        // MiniMax's own codes: 1008 = insufficient balance, 1004 = auth failed.
        val minimaxQuota = Regex("""\b1008\b""").containsMatchIn(e)
        val minimaxAuth = Regex("""\b1004\b""").containsMatchIn(e)
        return when {
            http402 ||
                e.contains("insufficient") ||
                e.contains("quota") ||
                e.contains("balance") ||
                e.contains("credit") ||
                e.contains("billing") ||
                e.contains("payment required") ||
                minimaxQuota -> Failure.QUOTA

            http401or403 ||
                e.contains("unauthor") ||
                e.contains("forbidden") ||
                e.contains("invalid api key") ||
                e.contains("secret key") ||
                e.contains("login fail") ||
                e.contains("authentication") ||
                minimaxAuth -> Failure.AUTH

            else -> Failure.OTHER
        }
    }

    /** Records that [provider] served a real [purpose] request at [now] — drives the status row. */
    fun markOk(
        prefs: SharedPreferences,
        provider: Provider,
        purpose: ProviderConfig.Purpose,
        now: Long = System.currentTimeMillis(),
    ) {
        prefs.edit().putLong(okKey(provider, purpose), now).apply()
    }

    fun lastOk(
        prefs: SharedPreferences,
        provider: Provider,
        purpose: ProviderConfig.Purpose,
    ): Long = prefs.getLong(okKey(provider, purpose), 0L)

    /**
     * Providers to try for [purpose], in chain order, minus anything currently
     * paused. Paused entries move to the back rather than disappearing: if
     * *everything* is paused the full chain comes back, because one doomed
     * request beats a silent failure on a guess that predates a top-up.
     */
    fun order(
        prefs: SharedPreferences,
        purpose: ProviderConfig.Purpose,
        now: Long = System.currentTimeMillis(),
    ): List<Provider> {
        val full = ProviderConfig.chain(prefs, purpose)
        val (healthy, paused) = full.partition { blocked(prefs, it, purpose, now) == null }
        return healthy + paused
    }

    fun sttChain(prefs: SharedPreferences): List<Provider> = order(prefs, ProviderConfig.Purpose.STT)

    fun chatChain(prefs: SharedPreferences): List<Provider> = order(prefs, ProviderConfig.Purpose.CHAT)

    private fun okKey(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
    ) = OK_PREFIX + purpose.name.lowercase() + "_" + provider.name.lowercase()

    private fun key(
        provider: Provider,
        purpose: ProviderConfig.Purpose,
    ) = PREFIX + purpose.name.lowercase() + "_" + provider.name.lowercase()
}

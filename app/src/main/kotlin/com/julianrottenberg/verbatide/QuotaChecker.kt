package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Backup-provider usage check.
 *
 * The user's rule: never pay the latency of a usage probe on the dictation
 * path, and still recover automatically once the primary is topped up again.
 * So this runs on its own schedule — at most once every 24 h, kicked off from
 * the settings screen — and the result is cached in prefs for the UI.
 *
 * There is no quota endpoint to call: none of the supported providers exposes a
 * usable one to a phone client. The cheapest honest signal is the thing we
 * actually care about — can this provider serve one tiny chat request? A 402
 * or 401 means no, anything else means don't block it.
 */
object QuotaChecker {
    private const val TAG = "QuotaChecker"

    private const val KEY_LAST_CHECK = "usage_last_check_at"
    private const val KEY_LAST_SUMMARY = "usage_last_check_summary"

    const val DAY_MS = 24L * 60 * 60 * 1000

    /** Short timeouts: this runs in the background and must never linger. */
    private val client = Http.client(readSeconds = 20, writeSeconds = 10, connectSeconds = 10)

    /** Guard against two concurrent probe runs — a CAS, so races lose cleanly. */
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    enum class Verdict { OK, BLOCKED, UNKNOWN }

    data class Probe(val verdict: Verdict, val label: String)

    fun lastCheckAt(prefs: SharedPreferences): Long = prefs.getLong(KEY_LAST_CHECK, 0L)

    fun lastSummary(prefs: SharedPreferences): String = prefs.getString(KEY_LAST_SUMMARY, "") ?: ""

    fun needsDailyCheck(
        prefs: SharedPreferences,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val last = lastCheckAt(prefs)
        return last <= 0L || now - last >= DAY_MS
    }

    /** Settings-row subtitle. */
    fun describe(
        ctx: Context,
        prefs: SharedPreferences,
        now: Long = System.currentTimeMillis(),
    ): String {
        val last = lastCheckAt(prefs)
        if (last <= 0L) {
            return ctx.getString(
                if (prefs.getBoolean(KEY_DAILY_CHECK, DEF_DAILY_CHECK)) R.string.quota_never_checked else R.string.quota_never_checked_off,
            )
        }
        val paused =
            providersToCheck(prefs).filter { p ->
                ProviderConfig.Purpose.entries.any { ProviderHealth.isBlocked(prefs, p, it, now) }
            }
        val next = nextIn(prefs, now).let { if (it <= 0L) ctx.getString(R.string.quota_due_now) else timeUntilText(ctx, it) }
        val pausedText =
            if (paused.isEmpty()) {
                ""
            } else {
                " · " + ctx.getString(R.string.quota_paused, paused.joinToString(", ") { p -> p.displayName })
            }
        return ctx.getString(R.string.quota_checked, timeAgoText(ctx, now - last), next, pausedText)
    }

    /**
     * A probe result in the user's language. [Probe.label] stays a fixed
     * English note: it is what a provider block stores and the log shows.
     */
    private fun probeText(
        ctx: Context,
        probe: Probe,
    ): String =
        when {
            probe.label == "OK" -> ctx.getString(R.string.quota_probe_ok)
            probe.label == "out of quota" -> ctx.getString(R.string.quota_probe_no_credit)
            probe.label == "key rejected" -> ctx.getString(R.string.quota_probe_key_rejected)
            probe.label == "rate limited" -> ctx.getString(R.string.quota_probe_rate_limited)
            probe.label.startsWith("HTTP ") -> probe.label
            else -> ctx.getString(R.string.quota_probe_unreachable)
        }

    /** Resource-backed age label for the Diagnostics row. */
    private fun timeAgoText(
        ctx: Context,
        ageMs: Long,
    ): String =
        when {
            ageMs < 2 * 60 * 1000 -> ctx.getString(R.string.quota_ago_just_now)
            ageMs < 60 * 60 * 1000 -> ctx.getString(R.string.quota_ago_minutes, ageMs / (60 * 1000))
            ageMs < DAY_MS -> ctx.getString(R.string.quota_ago_hours, ageMs / (60 * 60 * 1000))
            else -> ctx.getString(R.string.quota_ago_days, ageMs / DAY_MS)
        }

    /** Resource-backed countdown label for the diagnostics row. */
    private fun timeUntilText(
        ctx: Context,
        inMs: Long,
    ): String =
        when {
            inMs <= 0L -> ctx.getString(R.string.quota_due_now)
            inMs < 60 * 1000 -> ctx.getString(R.string.quota_in_less_minute)
            inMs < 60 * 60 * 1000 -> ctx.getString(R.string.quota_in_minutes, inMs / (60 * 1000))
            inMs < DAY_MS -> ctx.getString(R.string.quota_in_hours, inMs / (60 * 60 * 1000))
            else -> ctx.getString(R.string.quota_in_days, inMs / DAY_MS)
        }

    /** Milliseconds until the next scheduled automatic check (0 when one is due). */
    fun nextIn(
        prefs: SharedPreferences,
        now: Long = System.currentTimeMillis(),
    ): Long {
        val last = lastCheckAt(prefs)
        if (last <= 0L) return 0L
        return (last + DAY_MS - now).coerceAtLeast(0L)
    }

    /**
     * Called from the always-on accessibility service (service start, dictation
     * start) and from the settings screen. No-ops when checked recently or when
     * another run is already in flight — the guard is a prefs read, so calling it
     * on the dictation path costs nothing; the probe always runs on its own
     * thread and never blocks recording or transcription.
     */
    fun maybeCheckDaily(ctx: Context) {
        val app = ctx.applicationContext
        val prefs = SecurePrefs.plainPrefs(app)
        if (!dailyCheckWanted(prefs)) return
        if (!needsDailyCheck(prefs)) return
        runInBackground(app, null)
    }

    /** User setting (Diagnostics); off by default, see [DEF_DAILY_CHECK]. */
    const val KEY_DAILY_CHECK = "usage_check_daily"

    /**
     * Off unless the user turns it on: it is a network request nobody asked
     * for at that moment, and dictation already moves past an empty or
     * rejected provider and pauses it when that happens.
     */
    const val DEF_DAILY_CHECK = false

    /**
     * The daily check only runs when it is switched on (it is off by
     * default, see [DEF_DAILY_CHECK]) and the cloud is
     * actually in use: cloud transcription, cleanup, or the on-device cloud
     * fallback. An on-device user with cleanup off makes no background
     * requests at all, even with keys saved.
     */
    internal fun dailyCheckWanted(prefs: SharedPreferences): Boolean {
        if (!prefs.getBoolean(KEY_DAILY_CHECK, DEF_DAILY_CHECK)) return false
        val cloudStt = !prefs.getBoolean(AppPrefs.KEY_USE_LOCAL, true) || prefs.getBoolean(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, false)
        val cleanup = prefs.getBoolean(AppPrefs.KEY_CLEANUP_ON, false)
        return cloudStt || cleanup
    }

    /** The "check now" button: same probe, ignoring the daily guard. */
    fun checkNow(
        ctx: Context,
        onDone: (String) -> Unit,
    ) = runInBackground(ctx.applicationContext, onDone)

    private fun runInBackground(
        ctx: Context,
        onDone: ((String) -> Unit)?,
    ) {
        // A second request while one is in flight still gets an answer — returning
        // silently left the caller's "Checking…" subtitle stuck forever. CAS, so
        // the dictation-start kick and the Check-now button cannot both pass.
        if (!running.compareAndSet(false, true)) {
            onDone?.invoke(ctx.getString(R.string.quota_already_running))
            return
        }
        Thread {
            val summary =
                try {
                    runCheck(ctx)
                } catch (e: Exception) {
                    Log.w(TAG, "usage check failed: ${e.javaClass.simpleName}")
                    ctx.getString(R.string.quota_check_failed)
                } finally {
                    running.set(false)
                }
            Handler(Looper.getMainLooper()).post { onDone?.invoke(summary) }
        }.start()
    }

    /**
     * Probes every provider the user actually wired up — both chains,
     * deduplicated — and records the outcome per provider. Returns the summary
     * kept in prefs.
     */
    internal fun runCheck(ctx: Context): String {
        val prefs = SecurePrefs.plainPrefs(ctx)
        val providers = providersToCheck(prefs)
        val parts = mutableListOf<String>()
        for (provider in providers) {
            // Transcription-only providers have no chat endpoint we could probe
            // cheaply. Instead of leaving a 24 h block in place until it expires,
            // release it here: the next dictation is the probe, and at one request
            // per day a still-empty account costs nothing.
            if (!provider.supportsChat) {
                if (SecurePrefs.getSttApiKey(ctx, provider).isBlank()) {
                    parts += ctx.getString(R.string.quota_part_no_stt_key, provider.displayName)
                } else if (ProviderHealth.isBlocked(prefs, provider, ProviderConfig.Purpose.STT)) {
                    // No chat endpoint to probe, so releasing the block here would
                    // clear a real quota exhaustion without evidence and every
                    // dictation would re-pay the doomed request. The 24 h TTL is
                    // the retry: the first dictation after expiry is the probe.
                    val left =
                        ProviderHealth
                            .blocked(prefs, provider, ProviderConfig.Purpose.STT)
                            ?.let { ProviderHealth.BLOCK_TTL_MS - (System.currentTimeMillis() - it.at) }
                            ?: 0L
                    parts += ctx.getString(R.string.quota_part_paused_stt, provider.displayName, timeUntilText(ctx, left.coerceAtLeast(0)))
                } else {
                    parts += ctx.getString(R.string.quota_part_not_probed, provider.displayName)
                }
                continue
            }
            val apiKey = SecurePrefs.getChatApiKey(ctx, provider)
            if (apiKey.isBlank()) {
                parts += ctx.getString(R.string.quota_part_no_chat_key, provider.displayName)
                continue
            }
            val (url, model) = endpointFor(prefs, provider) ?: continue
            val probe = probe(url, model, apiKey)
            when (probe.verdict) {
                Verdict.OK -> {
                    ProviderHealth.clear(prefs, provider, ProviderConfig.Purpose.CHAT)
                    ProviderHealth.markOk(prefs, provider, ProviderConfig.Purpose.CHAT)
                }

                Verdict.BLOCKED -> ProviderHealth.block(prefs, provider, ProviderConfig.Purpose.CHAT, probe.label)
                // Inconclusive — leave whatever we already knew in place.
                Verdict.UNKNOWN -> Unit
            }
            parts += "${provider.displayName}: ${probeText(ctx, probe)}"
        }
        val summary = if (parts.isEmpty()) ctx.getString(R.string.quota_nothing_to_check) else parts.joinToString(" · ")
        prefs
            .edit()
            .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
            .putString(KEY_LAST_SUMMARY, summary)
            .apply()
        Log.i(TAG, "usage check: $summary")
        return summary
    }

    /** Only the chains in use: no request to a transcription provider while on-device, none for cleanup while it is off. */
    private fun providersToCheck(prefs: SharedPreferences): List<Provider> {
        val cloudStt = !prefs.getBoolean(AppPrefs.KEY_USE_LOCAL, true) || prefs.getBoolean(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, false)
        val cleanup = prefs.getBoolean(AppPrefs.KEY_CLEANUP_ON, false)
        val stt = if (cloudStt) ProviderConfig.chain(prefs, ProviderConfig.Purpose.STT) else emptyList()
        val chat = if (cleanup) ProviderConfig.chain(prefs, ProviderConfig.Purpose.CHAT) else emptyList()
        return (stt + chat).distinct()
    }
    /** Chat endpoint + model for a provider, honouring the active overrides. */
    private fun endpointFor(
        prefs: SharedPreferences,
        provider: Provider,
    ): Pair<String, String>? {
        val url = ProviderConfig.chatUrlFor(prefs, provider)
        if (url.isBlank()) return null
        val model = ProviderConfig.chatModelFor(prefs, provider)
        if (model.isBlank()) return null
        return url to model
    }

    enum class KeyCheck { WORKS, REJECTED, NO_CREDIT, UNREACHABLE, NOT_CHECKABLE }

    /**
     * Checks a key the user just saved, with the same one tiny request as the
     * usage check, sent only because the user saved it. Providers without a
     * chat endpoint (fal.ai) and Custom endpoints (whose transcription and
     * chat addresses differ) are not checked. Blocking: call off the main
     * thread.
     */
    fun checkKey(
        prefs: SharedPreferences,
        provider: Provider,
        apiKey: String,
    ): KeyCheck {
        if (!provider.supportsChat || provider == Provider.CUSTOM || apiKey.isBlank()) return KeyCheck.NOT_CHECKABLE
        val (url, model) = endpointFor(prefs, provider) ?: return KeyCheck.NOT_CHECKABLE
        val probe = probe(url, model, apiKey)
        return when {
            probe.verdict == Verdict.OK -> {
                // A pause from the previous key no longer applies.
                ProviderConfig.Purpose.entries.forEach { ProviderHealth.clear(prefs, provider, it) }
                KeyCheck.WORKS
            }
            probe.label == "out of quota" -> KeyCheck.NO_CREDIT
            probe.verdict == Verdict.BLOCKED -> KeyCheck.REJECTED
            else -> KeyCheck.UNREACHABLE
        }
    }

    /**
     * One tiny chat completion. Synchronous on purpose — callers run this off
     * the main thread.
     */
    internal fun probe(
        url: String,
        model: String,
        apiKey: String,
    ): Probe {
        val body =
            JSONObject()
                .put("model", model)
                .put(
                    "messages",
                    JSONArray().put(JSONObject().put("role", "user").put("content", "ok")),
                ).put("max_tokens", 8)
                .put("temperature", 0.0)
                .apply {
                    // MiniMax defaults to effort=max; a probe should not think.
                    if (Hosts.isMiniMax(url)) put("reasoning_effort", "low")
                }.toString()
                .toRequestBody("application/json".toMediaType())

        val request =
            Request
                .Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .post(body)
                .build()

        return try {
            client.newCall(request).execute().use { response ->
                val text = runCatching { HttpBodies.readCapped(response) }.getOrDefault("")
                // The status goes in with the body, so classify()'s rule that a
                // 5xx is never "out of quota" applies: a 503 page that mentions
                // "credit" must not park a working account for a day.
                val failure = ProviderHealth.classify("HTTP ${response.code} $text")
                when {
                    response.isSuccessful -> {
                        Probe(Verdict.OK, "OK")
                    }

                    response.code == 402 || failure == ProviderHealth.Failure.QUOTA -> {
                        Probe(Verdict.BLOCKED, "out of quota")
                    }

                    response.code == 401 || response.code == 403 || failure == ProviderHealth.Failure.AUTH -> {
                        Probe(Verdict.BLOCKED, "key rejected")
                    }

                    response.code == 429 -> {
                        Probe(Verdict.OK, "rate limited")
                    }

                    else -> {
                        Probe(Verdict.UNKNOWN, "HTTP ${response.code}")
                    }
                }
            }
        } catch (e: Exception) {
            // The class, not the message: it is stored and logged, and a
            // message can carry the address it failed to reach.
            Probe(Verdict.UNKNOWN, "unreachable (${e.javaClass.simpleName})")
        }
    }

}

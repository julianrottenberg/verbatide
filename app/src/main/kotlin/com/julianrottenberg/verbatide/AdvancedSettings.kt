package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences

/**
 * The "Show advanced settings" switch and the rule for its first value.
 *
 * Basic screens show what most people set once: engine, model, provider and
 * key, language, cleanup on or off, history and privacy. Advanced adds what is
 * for tuning: fallback order, keys for providers behind the first, model
 * overrides, cleanup levels, the wording guard and reasoning, the cloud
 * fallback, size limits and the WebDAV backup.
 *
 * Hiding a control never changes what it does. So an install that already
 * differs from the defaults in any of those starts with the switch on
 * ([migrate]), and nothing a user configured disappears from view.
 */
object AdvancedSettings {
    const val KEY_SHOW = "show_advanced_settings"
    const val DEF_SHOW = false

    fun shown(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_SHOW, DEF_SHOW)

    /**
     * Decides the first value once, at app start. A new install (nothing stored
     * yet) starts hidden; an existing one starts shown when
     * [differsFromDefaults] or a key sits behind the first provider.
     */
    fun migrate(ctx: Context) {
        val prefs = AppPrefs.of(ctx)
        if (prefs.contains(KEY_SHOW)) return
        val configured = prefs.all.isNotEmpty() && (differsFromDefaults(prefs) || hasKeyBehindFirst(ctx, prefs))
        prefs.edit().putBoolean(KEY_SHOW, configured).apply()
    }

    /**
     * After an import: settings that came with it and would be hidden turn the
     * switch on, so a restored configuration is visible. Never turns it off.
     */
    fun revealIfConfigured(ctx: Context) {
        val prefs = AppPrefs.of(ctx)
        if (shown(prefs)) return
        if (differsFromDefaults(prefs) || hasKeyBehindFirst(ctx, prefs)) prefs.edit().putBoolean(KEY_SHOW, true).apply()
    }

    /** True when a setting that only the advanced screens show is not at its default. Preferences only. */
    fun differsFromDefaults(prefs: SharedPreferences): Boolean {
        for (purpose in ProviderConfig.Purpose.entries) {
            if (ProviderConfig.chain(prefs, purpose).size > 1) return true
        }
        val overrides = prefs.all.filter { (k, v) -> (k.startsWith("stt_model_override") || k.startsWith("chat_model_override")) && !(v as? String).isNullOrBlank() }
        return overrides.isNotEmpty() ||
            CleanupLevel.current(prefs) != CleanupLevel.DEFAULT ||
            prefs.getBoolean(CleanupLevel.KEY_GUARD, CleanupLevel.DEF_GUARD) != CleanupLevel.DEF_GUARD ||
            prefs.getString(AppPrefs.KEY_REASONING, "off") != "off" ||
            prefs.getBoolean(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, false) ||
            prefs.getInt(HistoryManager.KEY_HISTORY_MAX_MB, HistoryManager.DEF_MAX_MB) != HistoryManager.DEF_MAX_MB ||
            prefs.getInt(RecordingStore.KEY_KEEP_MAX, RecordingStore.DEF_KEEP_MAX) != RecordingStore.DEF_KEEP_MAX ||
            prefs.getString(CloudBackup.KEY_URL, "").orEmpty().isNotBlank()
    }

    /** A stored key for a provider other than the first of its chain, for either half. Reads the key store. */
    internal fun hasKeyBehindFirst(
        ctx: Context,
        prefs: SharedPreferences,
    ): Boolean =
        runCatching {
            ProviderConfig.Purpose.entries.any { purpose ->
                val first = ProviderConfig.primary(prefs, purpose)
                purpose.eligible().any { p ->
                    p != first &&
                        (if (purpose == ProviderConfig.Purpose.STT) SecurePrefs.getSttApiKey(ctx, p) else SecurePrefs.getChatApiKey(ctx, p)).isNotBlank()
                }
            }
        }.getOrDefault(false)
}

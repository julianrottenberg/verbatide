package com.julianrottenberg.verbatide.ui.screens

import androidx.annotation.StringRes
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.R
import java.util.Locale

/**
 * Pure helpers shared by the Transcription, Cleanup and Diagnostics screens.
 * No Android types beyond resource ids, so they are covered by plain JUnit tests.
 */
object SettingsLogic {
    /**
     * A stored key shown without giving much of it away: only the last four
     * characters, and only when the key is long enough that four characters are
     * a small part of it. Returns "" for a blank key.
     */
    fun maskKey(key: String): String {
        val k = key.trim()
        if (k.isEmpty()) return ""
        if (k.length < 12) return "••••"
        return "•••• " + k.takeLast(4)
    }

    /** What is wrong with a typed endpoint address; the UI resolves [messageRes]. */
    enum class EndpointProblem(
        @StringRes val messageRes: Int,
    ) {
        NOT_HTTPS(R.string.settings_endpoint_https),
        HTTP_NOT_LOCALHOST(R.string.settings_endpoint_localhost),
    }

    /**
     * Problem with an endpoint address typed into a field, or null when it is
     * acceptable. Blank is acceptable (it clears the address). Same rules as the
     * old dialogs: https, or http only for localhost / 127.0.0.1.
     */
    fun validateEndpoint(raw: String): EndpointProblem? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (!ProviderConfig.isValidCustomUrl(t)) return EndpointProblem.NOT_HTTPS
        if (t.startsWith("http://", ignoreCase = true) && !ProviderConfig.isLoopbackHttp(t)) {
            return EndpointProblem.HTTP_NOT_LOCALHOST
        }
        return null
    }

    /** Host part of a URL for a subtitle, or "" when it cannot be parsed. */
    fun hostOf(url: String): String =
        try {
            java.net.URL(url).host.orEmpty()
        } catch (_: Exception) {
            ""
        }

    data class Language(
        val code: String,
        @StringRes val labelRes: Int,
    )

    val languages =
        listOf(
            Language("auto", R.string.language_auto),
            Language("en", R.string.language_en),
            Language("de", R.string.language_de),
            Language("es", R.string.language_es),
            Language("fr", R.string.language_fr),
            Language("it", R.string.language_it),
            Language("pt", R.string.language_pt),
            Language("nl", R.string.language_nl),
            Language("pl", R.string.language_pl),
            Language("ru", R.string.language_ru),
            Language("tr", R.string.language_tr),
            Language("ja", R.string.language_ja),
            Language("ko", R.string.language_ko),
            Language("zh", R.string.language_zh),
        )

    /** Two or three lowercase letters after trimming; null when it is not a language code. */
    fun normalizeLanguageCode(raw: String): String? {
        val code = raw.trim().lowercase(Locale.ROOT)
        return code.takeIf { it.matches(Regex("^[a-z]{2,3}$")) }
    }

    /**
     * Display name for [code] as a resource. Unknown codes resolve to
     * [R.string.language_custom], which takes the code as its only argument.
     */
    @StringRes
    fun languageLabelRes(code: String): Int = languages.firstOrNull { it.code == code }?.labelRes ?: R.string.language_custom

    /**
     * English fallback name for callers without a Context. Only the
     * transcription screen still calls this; prefer [languageLabelRes] there.
     */
    fun languageLabel(code: String): String =
        when (code) {
            "auto" -> "Auto-detect"
            "en" -> "English"
            "de" -> "German"
            "es" -> "Spanish"
            "fr" -> "French"
            "it" -> "Italian"
            "pt" -> "Portuguese"
            "nl" -> "Dutch"
            "pl" -> "Polish"
            "ru" -> "Russian"
            "tr" -> "Turkish"
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "zh" -> "Chinese"
            else -> "Custom ($code)"
        }

    fun audioSeconds(wavBytes: Int): Double = (wavBytes - 44).coerceAtLeast(0) / 32000.0

    /** One decimal place with a dot, for the benchmark confirmation. */
    fun secondsLabel(
        seconds: Double,
        locale: Locale = Locale.getDefault(),
    ): String = String.format(locale, "%.1f", seconds)

    /** Newest-first log text, capped at [maxChars] without cutting a line in half. */
    fun newestFirst(
        lines: List<String>,
        maxChars: Int = 20_000,
    ): String {
        val out = StringBuilder()
        for (line in lines.asReversed()) {
            if (out.isNotEmpty() && out.length + line.length + 1 > maxChars) break
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
        }
        return out.toString()
    }
}

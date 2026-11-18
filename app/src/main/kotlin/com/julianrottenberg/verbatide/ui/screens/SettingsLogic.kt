package com.julianrottenberg.verbatide.ui.screens

import com.julianrottenberg.verbatide.ProviderConfig
import java.util.Locale

/**
 * Pure helpers shared by the Transcription, Cleanup and Diagnostics screens.
 * No Android types, so they are covered by plain JUnit tests.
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

    /**
     * Error text for an endpoint address typed into a field, or null when it is
     * acceptable. Blank is acceptable (it clears the address). Same rules as the
     * old dialogs: https, or http only for localhost / 127.0.0.1.
     */
    fun validateEndpoint(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (!ProviderConfig.isValidCustomUrl(t)) return "Enter a full web address that starts with https://"
        if (t.startsWith("http://", ignoreCase = true) && !ProviderConfig.isLoopbackHttp(t)) {
            return "http:// is only allowed for localhost. Use https://"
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
        val label: String,
        val code: String,
    )

    val languages =
        listOf(
            Language("Auto-detect", "auto"),
            Language("English", "en"),
            Language("German", "de"),
            Language("Spanish", "es"),
            Language("French", "fr"),
            Language("Italian", "it"),
            Language("Portuguese", "pt"),
            Language("Dutch", "nl"),
            Language("Polish", "pl"),
            Language("Russian", "ru"),
            Language("Turkish", "tr"),
            Language("Japanese", "ja"),
            Language("Korean", "ko"),
            Language("Chinese", "zh"),
        )

    /** Two or three lowercase letters after trimming; null when it is not a language code. */
    fun normalizeLanguageCode(raw: String): String? {
        val code = raw.trim().lowercase(Locale.ROOT)
        return code.takeIf { it.matches(Regex("^[a-z]{2,3}$")) }
    }

    fun languageLabel(code: String): String = languages.firstOrNull { it.code == code }?.label ?: "Custom ($code)"

    fun audioSeconds(wavBytes: Int): Double = (wavBytes - 44).coerceAtLeast(0) / 32000.0

    /** Body text of the "Run benchmark?" confirmation. */
    fun benchmarkConfirmText(
        sttCount: Int,
        chatCount: Int,
        localCount: Int,
        missingCount: Int,
        seconds: Double,
    ): String {
        val secs = String.format(Locale.US, "%.1f", seconds)
        val localNote = if (localCount > 0) " plus $localCount installed on-device model(s)" else ""
        val missingNote =
            if (missingCount > 0) " $missingCount on-device model(s) are not installed; you can add them before the run." else ""
        return "$sttCount transcription and $chatCount cleanup provider(s)$localNote will each get one " +
            "request with the same ${secs}s of audio. Providers outside the fallback order are " +
            "tested too. Every cloud provider is billed once.$missingNote"
    }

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

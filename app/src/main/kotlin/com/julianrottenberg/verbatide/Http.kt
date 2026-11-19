package com.julianrottenberg.verbatide

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * One connection pool and dispatcher for the whole app. Each caller derives
 * its own client with [client], which only changes timeouts, so a provider
 * connection opened for transcription is reused by cleanup and the usage
 * check instead of every subsystem keeping its own pool and threads.
 */
object Http {
    private val base: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).build()

    fun client(
        readSeconds: Long,
        writeSeconds: Long,
        connectSeconds: Long = 15,
    ): OkHttpClient =
        base
            .newBuilder()
            .connectTimeout(connectSeconds, TimeUnit.SECONDS)
            .readTimeout(readSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeSeconds, TimeUnit.SECONDS)
            .build()
}

/**
 * Which provider an endpoint URL belongs to, by host, for request quirks
 * (form fields, reasoning parameters, vocabulary hints). Matching the host
 * rather than any part of the URL keeps a Custom endpoint whose path merely
 * mentions a provider ("/proxy/minimax/…") from getting that provider's
 * request shape.
 */
object Hosts {
    /** The host only, for logs: an address can carry a key in its query or user info. */
    fun forLog(url: String): String = host(url).ifEmpty { "?" }

    private fun host(url: String): String =
        runCatching { java.net.URI(url.trim()).host?.lowercase(java.util.Locale.ROOT) }.getOrNull().orEmpty()

    /** True when [url]'s host is [domain] or one of its subdomains. */
    fun matches(
        url: String,
        domain: String,
    ): Boolean {
        val h = host(url)
        return h == domain || h.endsWith(".$domain")
    }

    fun isTogether(url: String) = matches(url, "together.ai") || matches(url, "together.xyz")

    fun isMiniMax(url: String) = matches(url, "minimax.io") || matches(url, "minimaxi.com") || matches(url, "minimax.chat")

    fun isOpenAi(url: String) = matches(url, "api.openai.com")

    fun isGroq(url: String) = matches(url, "api.groq.com")

    fun isOpenRouter(url: String) = matches(url, "openrouter.ai")

    fun isMistral(url: String) = matches(url, "mistral.ai")
}

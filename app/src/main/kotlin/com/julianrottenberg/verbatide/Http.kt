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

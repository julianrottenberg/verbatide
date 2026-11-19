package com.julianrottenberg.verbatide

import okhttp3.Response
import java.io.IOException

/**
 * Reads a response body with a hard size limit. `body.string()` buffers
 * whatever the server sends, so a hostile or broken endpoint (a Custom URL is
 * user-supplied) could make the app allocate without bound. Transcripts,
 * cleanups and usage answers are a few kilobytes; 2 MB is far above any
 * legitimate reply.
 */
object HttpBodies {
    const val MAX_BYTES = 2L * 1024 * 1024

    @Throws(IOException::class)
    fun readCapped(
        response: Response,
        maxBytes: Long = MAX_BYTES,
    ): String {
        val body = response.body ?: return ""
        val source = body.source()
        // request() pulls at most maxBytes + 1 into the buffer; a body that
        // fills past the cap is refused without reading the rest.
        if (source.request(maxBytes + 1)) throw IOException("Response larger than ${maxBytes / 1024} kB refused")
        return source.buffer.readString(body.contentType()?.charset() ?: Charsets.UTF_8)
    }
}

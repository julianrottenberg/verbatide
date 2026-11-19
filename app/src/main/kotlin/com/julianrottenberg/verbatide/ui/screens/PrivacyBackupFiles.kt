package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import android.net.Uri
import com.julianrottenberg.verbatide.R
import java.io.ByteArrayOutputStream
import java.io.IOException

internal fun writeText(
    context: Context,
    uri: Uri,
    text: String,
) {
    context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) }
        ?: throw IOException(context.getString(R.string.privacy_file_open_failed))
}

internal fun readText(
    context: Context,
    uri: Uri,
): String {
    // A settings file is a few KB; refuse anything huge before parsing it.
    val stream = context.contentResolver.openInputStream(uri) ?: throw IOException(context.getString(R.string.privacy_file_open_failed))
    return stream.use { s ->
        // Bounded read by hand: InputStream.readNBytes needs API 33 and the app
        // runs from API 30, where it would crash.
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_BACKUP_BYTES) throw IOException(context.getString(R.string.privacy_file_too_large))
        }
        String(out.toByteArray(), Charsets.UTF_8)
    }
}

private const val MAX_BACKUP_BYTES = 2 * 1024 * 1024

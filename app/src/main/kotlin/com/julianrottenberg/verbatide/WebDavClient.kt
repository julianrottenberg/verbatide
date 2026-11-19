package com.julianrottenberg.verbatide

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * The few WebDAV calls a backup needs: put a file, get it back, and create
 * the folder when the server says it is missing. Works with Nextcloud,
 * ownCloud, Synology, Apache mod_dav and the like.
 *
 * Redirects are not followed: the request carries the user's server
 * password, and a redirect is the one way it could be sent somewhere the user
 * did not type. A server that redirects gets reported as such.
 */
internal class WebDavClient(
    private val folder: HttpUrl,
    private val user: String,
    private val password: String,
    private val client: OkHttpClient = Http.client(readSeconds = 120, writeSeconds = 120).newBuilder().followRedirects(false).followSslRedirects(false).build(),
) {
    sealed interface Result {
        data object Ok : Result

        data object NotFound : Result

        /** Wrong user name or password (401/403). */
        data object Rejected : Result

        data class Failed(
            val reason: String,
        ) : Result
    }

    private fun fileUrl(name: String): HttpUrl = folder.newBuilder().addPathSegment(name).build()

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("Authorization", Credentials.basic(user, password, Charsets.UTF_8))

    /** Uploads [text] as [name] into the folder, creating the folder once if the server asks for it (409). */
    fun put(
        name: String,
        text: String,
    ): Result {
        val first = putOnce(name, text)
        if (first !is Result.Failed || first.reason != CONFLICT) return first
        // 409: the folder does not exist yet. Create it, then try once more.
        val made = mkcol()
        if (made != Result.Ok) return made
        return putOnce(name, text).let { if (it is Result.Failed && it.reason == CONFLICT) Result.Failed("HTTP 409") else it }
    }

    private fun putOnce(
        name: String,
        text: String,
    ): Result {
        val body = text.toRequestBody("application/octet-stream".toMediaType())
        return execute(request(fileUrl(name)).put(body).build()) { code ->
            when (code) {
                in 200..299 -> Result.Ok
                409 -> Result.Failed(CONFLICT)
                else -> null
            }
        }
    }

    /** The file's text, or [Result.NotFound]. */
    fun get(name: String): Pair<Result, String?> =
        try {
            client.newCall(request(fileUrl(name)).get().build()).execute().use { response ->
                when (val code = response.code) {
                    in 200..299 -> Result.Ok to HttpBodies.readCapped(response, MAX_BACKUP_BYTES)
                    else -> status(code) to null
                }
            }
        } catch (e: IOException) {
            Result.Failed(e.javaClass.simpleName) to null
        }

    /** Creates the folder (one level). 405 means it already exists. */
    fun mkcol(): Result =
        execute(request(folder).method("MKCOL", null).build()) { code ->
            when (code) {
                in 200..299, 405 -> Result.Ok
                409 -> Result.Failed("the folder's parent does not exist")
                else -> null
            }
        }

    private fun execute(
        req: Request,
        decide: (Int) -> Result?,
    ): Result =
        try {
            client.newCall(req).execute().use { response ->
                decide(response.code) ?: status(response.code)
            }
        } catch (e: IOException) {
            Result.Failed(e.javaClass.simpleName)
        }

    private fun status(code: Int): Result =
        when (code) {
            in 200..299 -> Result.Ok
            401, 403 -> Result.Rejected
            404 -> Result.NotFound
            in 300..399 -> Result.Failed("the server redirected (HTTP $code); use the address it redirects to")
            else -> Result.Failed("HTTP $code")
        }

    companion object {
        private const val CONFLICT = "conflict"

        /** History is capped well below this; a larger file is not ours. */
        const val MAX_BACKUP_BYTES = 32L * 1024 * 1024

        /**
         * The folder URL the user typed, normalised to end in a slash, or null
         * when it is not usable: https only (plain http only to this phone,
         * like the network security config), and no user:password@ in it.
         */
        fun folderUrl(raw: String): HttpUrl? {
            val t = raw.trim()
            if (t.isEmpty()) return null
            val u = t.toHttpUrlOrNull() ?: return null
            if (u.username.isNotEmpty() || u.password.isNotEmpty()) return null
            val local = u.host == "localhost" || u.host == "127.0.0.1"
            if (u.scheme != "https" && !(u.scheme == "http" && local)) return null
            return if (u.encodedPath.endsWith("/")) u else u.newBuilder().addPathSegment("").build()
        }
    }
}

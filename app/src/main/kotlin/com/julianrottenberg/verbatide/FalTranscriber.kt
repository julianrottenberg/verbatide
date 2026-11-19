package com.julianrottenberg.verbatide

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * fal.ai Queue-based STT via Wizper (whisper v3 large).
 *
 * Wizper rejects data: URIs (see: https://fal.ai/models/fal-ai/wizper?share=... ) —
 * we must use fal Storage: initiate upload -> PUT bytes -> use file_url as audio_url.
 *
 * Queue: POST https://queue.fal.run/fal-ai/wizper     -> {request_id, status_url, response_url}
 *        poll GET status_url -> {status: ...}
 *        GET response_url   -> {text, chunks, languages}
 *
 * Model card: https://fal.ai/models/fal-ai/wizper/api — defaults to
 * language="en" and task="transcribe"; to support auto-detect we must
 * send language: null explicitly so wizper does not force English output.
 * Auth is `Authorization: Key <key>` (not Bearer).
 */
object FalTranscriber {

    private const val TAG = "FalTranscriber"
    private const val SUBMIT_URL = "https://queue.fal.run/fal-ai/wizper"
    // fal's JS SDK posts to https://rest.fal.ai/storage/upload/initiate
    // with {content_type, file_name}. This is the documented storage API.
    internal const val STORAGE_INIT_URL = "https://rest.fal.ai/storage/upload/initiate?storage_type=fal-cdn-v3"
    private const val MAX_POLL_MS = 90_000L
    private const val POLL_INTERVAL_MS = 1_000L
    private const val CANCELLED = "Cancelled"

    // Logging must never be able to abort a transcription: android.util.Log
    // throws in JVM unit tests, and a broken log sink should not take the
    // request down with it.
    private fun logD(msg: String) = runCatching { Log.d(TAG, msg) }

    private fun logW(msg: String) = runCatching { Log.w(TAG, msg) }

    private fun logE(
        msg: String,
        e: Throwable? = null,
    ) = runCatching { if (e == null) Log.e(TAG, msg) else Log.e(TAG, msg, e) }

    data class Result(val text: String?, val error: String?, val language: String? = null)

    /**
     * Cancellation for one [transcribe] call.
     *
     * The old single global flag meant a benchmark could abort a live dictation,
     * and a new transcription reset it, reviving the run that had just been
     * cancelled. Callers hold this handle and cancel only their own request.
     */
    class FalJob internal constructor() {
        private val cancelledFlag = AtomicBoolean(false)
        private val activeCall = AtomicReference<Call?>(null)

        val isCancelled: Boolean get() = cancelledFlag.get()

        fun cancel() {
            cancelledFlag.set(true)
            activeCall.getAndSet(null)?.cancel()
        }

        /**
         * Lets cancel() abort a blocking OkHttp call. A cancel that arrives
         * before the call is attached cancels it immediately.
         */
        internal fun attach(call: Call) {
            activeCall.set(call)
            if (cancelledFlag.get()) activeCall.getAndSet(null)?.cancel()
        }

        internal fun detach(call: Call) {
            activeCall.compareAndSet(call, null)
        }
    }

    private val inFlight: MutableSet<FalJob> = ConcurrentHashMap.newKeySet()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * Starts a transcription. The callback fires exactly once — success, error,
     * or a cancelled result — and the returned handle cancels only this call.
     */
    fun transcribe(
        wavData: ByteArray,
        apiKey: String,
        language: String? = null,
        callback: (Result) -> Unit,
    ): FalJob = start(OkHttpFalApi(client), wavData, apiKey, language, callback)

    /** Cancels every call currently in flight (kept for existing callers). */
    fun cancel() {
        inFlight.toList().forEach { it.cancel() }
    }

    internal fun start(
        api: FalApi,
        wavData: ByteArray,
        apiKey: String,
        language: String? = null,
        callback: (Result) -> Unit,
    ): FalJob {
        val job = FalJob()
        val delivered = AtomicBoolean(false)
        inFlight.add(job)
        thread(name = "fal-transcribe") {
            val result =
                try {
                    run(api, job, wavData, apiKey, language)
                } catch (e: Exception) {
                    logE("transcribe error", e)
                    Result(null, e.message ?: "Unknown fal.ai error")
                }
            inFlight.remove(job)
            // Every path terminates in a Result, but guard anyway: a callback
            // called twice injects the same text twice, which is worse than a
            // late error.
            if (delivered.compareAndSet(false, true)) callback(result)
        }
        return job
    }

    /** The whole request, without threads or callbacks. */
    internal fun run(
        api: FalApi,
        job: FalJob,
        wavData: ByteArray,
        apiKey: String,
        language: String? = null,
    ): Result {
        if (job.isCancelled) return Result(null, CANCELLED)
        if (wavData.size > TranscriberClient.MAX_WAV_BYTES) {
            return Result(null, "Audio too large (${wavData.size / (1024 * 1024)} MB > 25 MB)")
        }

        // Upload to fal Storage first — wizper rejects data: URIs
        // (https://fal.ai/models/fal-ai/wizper reports "Unsupported data URL" — Input {}).
        //
        // TODO(privacy): this PUTs the raw dictation audio to fal's storage
        // (fal-cdn-v3, file_url returned by rest.fal.ai) where it lives beyond
        // this request. fal has no documented delete API we can trust, so we do
        // not pretend to remove it. Say this plainly in the transcription
        // provider UI: choosing fal means the audio leaves the phone.
        val fileUrl = api.upload(apiKey, wavData, job)
        if (fileUrl == null) {
            return if (job.isCancelled) {
                Result(null, CANCELLED)
            } else {
                Result(null, "fal.ai upload failed — check API key and network")
            }
        }
        if (job.isCancelled) return Result(null, CANCELLED)

        val lang = language?.trim()?.takeIf { it.isNotBlank() && it.lowercase() != "auto" }?.lowercase()
        // language = null means auto-detect for wizper; "en" default
        // would force English output. Send null explicitly for auto.
        val languageJsonValue: Any = if (lang != null) lang else JSONObject.NULL

        val payload = JSONObject().apply {
            put("audio_url", fileUrl)
            put("task", "transcribe")
            put("language", languageJsonValue)
            put("version", "3")
            put("chunk_level", "segment")
        }

        val resp =
            try {
                api.postJson(SUBMIT_URL, apiKey, payload.toString(), job)
            } catch (e: Exception) {
                return if (job.isCancelled) Result(null, CANCELLED) else Result(null, "fal.ai submit failed: ${e.message}")
            }
        if (!resp.isSuccessful) return Result(null, "fal.ai ${resp.code}: ${resp.body.take(500)}")
        logD("Wizper submit ok (${resp.body.length} chars), language=${payload.opt("language")}")

        val obj =
            try {
                JSONObject(resp.body)
            } catch (e: Exception) {
                return Result(null, "fal.ai: invalid JSON (${e.message})")
            }

        val requestId = obj.optString("request_id", "").ifBlank { null }?.takeIf { REQUEST_ID.matches(it) }
        // The follow-up requests carry the API key, so the server-supplied
        // helper URLs are only used when they point at fal's queue over HTTPS;
        // otherwise they are rebuilt from a validated request id.
        val statusUrl = trustedQueueUrl(obj.optString("status_url", ""))
        val responseUrl = trustedQueueUrl(obj.optString("response_url", ""))
        val resolvedStatusUrl = statusUrl ?: requestId?.let { "https://$QUEUE_HOST/fal-ai/wizper/requests/$it/status" }
        val resolvedResponseUrl = responseUrl ?: requestId?.let { "https://$QUEUE_HOST/fal-ai/wizper/requests/$it" }

        if (resolvedStatusUrl == null || resolvedResponseUrl == null) {
            return Result(null, "fal.ai: missing request_id/status_url in response")
        }

        return pollAndFetch(api, job, apiKey, resolvedStatusUrl, resolvedResponseUrl, lang)
    }

    private const val QUEUE_HOST = "queue.fal.run"
    private val REQUEST_ID = Regex("^[A-Za-z0-9_-]{1,128}$")

    /** The URL if it is https without embedded credentials, else null. */
    internal fun httpsUrl(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        val u = t.toHttpUrlOrNull() ?: return null
        // The raw string is returned: a signed URL must reach OkHttp as fal wrote it.
        return if (u.scheme == "https" && u.username.isEmpty() && u.password.isEmpty()) t else null
    }

    /** The URL if it is https://queue.fal.run/… on the default port without credentials, else null. */
    internal fun trustedQueueUrl(raw: String?): String? {
        val u = raw?.trim()?.toHttpUrlOrNull() ?: return null
        val ok = u.scheme == "https" && u.host == QUEUE_HOST && u.port == 443 && u.username.isEmpty() && u.password.isEmpty()
        return if (ok) u.toString() else null
    }

    private fun pollAndFetch(
        api: FalApi,
        job: FalJob,
        apiKey: String,
        statusUrl: String,
        responseUrl: String,
        language: String?,
    ): Result {
        val deadline = System.currentTimeMillis() + MAX_POLL_MS
        while (System.currentTimeMillis() < deadline) {
            if (job.isCancelled) return Result(null, CANCELLED)
            api.sleep(POLL_INTERVAL_MS)
            if (job.isCancelled) return Result(null, CANCELLED)

            val statusResp =
                try {
                    api.get(statusUrl, apiKey, job)
                } catch (e: Exception) {
                    if (job.isCancelled) return Result(null, CANCELLED)
                    logW("status poll failed: ${e.message}")
                    continue
                }
            if (!statusResp.isSuccessful) {
                logW("status poll HTTP ${statusResp.code}")
                continue
            }

            val statusObj = try { JSONObject(statusResp.body) } catch (_: Exception) { continue }
            val status = statusObj.optString("status", "").lowercase()

            when (status) {
                "completed" ->
                    // A completed job whose result cannot be fetched must still
                    // answer the caller — this used to fall through to silence.
                    return fetchResult(api, job, apiKey, responseUrl, language)
                "failed", "error" -> {
                    val err = statusObj.optString("error", statusResp.body).take(500)
                    return Result(null, "fal.ai processing failed: $err")
                }
                else -> logD("wizper status: $status")
            }
        }

        if (job.isCancelled) return Result(null, CANCELLED)
        // Poll timeout — try one last fetch; some queues complete without the
        // status object updating cleanly.
        return fetchResult(
            api,
            job,
            apiKey,
            responseUrl,
            language,
            failure = "fal.ai request timed out",
        )
    }

    private fun fetchResult(
        api: FalApi,
        job: FalJob,
        apiKey: String,
        responseUrl: String,
        language: String?,
        failure: String? = null,
    ): Result {
        val resp =
            try {
                api.get(responseUrl, apiKey, job)
            } catch (e: Exception) {
                return if (job.isCancelled) {
                    Result(null, CANCELLED)
                } else {
                    Result(null, failure ?: "fal.ai could not fetch the result: ${e.message}")
                }
            }
        if (!resp.isSuccessful) {
            logW("fetch ${resp.code} (${resp.body.length} chars)")
            return Result(null, failure ?: "fal.ai could not fetch the result (HTTP ${resp.code})")
        }
        val obj =
            try {
                JSONObject(resp.body)
            } catch (e: Exception) {
                logW("fetch invalid JSON: ${e.message} — ${resp.body.take(500)}")
                return Result(null, failure ?: "fal.ai: the result was not valid JSON")
            }
        // wizper returns {text, chunks, languages} top-level, sometimes
        // wrapped as {output: {...}} or queue logs. Handle both.
        val text: String? = when {
            obj.has("text") -> obj.optString("text", "").trim()
            obj.has("output") && obj.get("output") is JSONObject ->
                (obj.get("output") as JSONObject).optString("text", "").trim()
            else -> null
        }
        if (text.isNullOrBlank()) {
            return Result(null, failure ?: "fal.ai returned an empty transcript")
        }
        return Result(text, null, language)
    }
}

/** Minimal HTTP surface, injected so the queue logic can be tested without a server. */
internal interface FalApi {
    fun upload(
        apiKey: String,
        wavData: ByteArray,
        job: FalTranscriber.FalJob,
    ): String?

    fun postJson(
        url: String,
        apiKey: String,
        json: String,
        job: FalTranscriber.FalJob,
    ): HttpReply

    fun get(
        url: String,
        apiKey: String,
        job: FalTranscriber.FalJob,
    ): HttpReply

    fun sleep(millis: Long)
}

internal data class HttpReply(
    val code: Int,
    val body: String,
) {
    val isSuccessful: Boolean get() = code in 200..299
}

private class OkHttpFalApi(
    private val client: OkHttpClient,
) : FalApi {
    override fun upload(
        apiKey: String,
        wavData: ByteArray,
        job: FalTranscriber.FalJob,
    ): String? {
        val initBody =
            JSONObject().apply {
                put("content_type", "audio/wav")
                put("file_name", "phonewhisper-${System.currentTimeMillis()}.wav")
            }.toString().toRequestBody("application/json".toMediaType())

        val initReq =
            Request.Builder()
                .url(FalTranscriber.STORAGE_INIT_URL)
                .header("Authorization", "Key $apiKey")
                .post(initBody)
                .build()

        val (uploadUrl, fileUrl) =
            try {
                call(initReq, job).use { r ->
                    val body = runCatching { HttpBodies.readCapped(r) }.getOrDefault("")
                    if (!r.isSuccessful) {
                        runCatching { Log.e("FalTranscriber", "storage initiate ${r.code}: $body") }
                        return null
                    }
                    val obj = JSONObject(body)
                    // The upload host is fal's choice (its CDN or a cloud bucket),
                    // so it is not pinned, but the audio only ever goes over https
                    // and never to a URL that carries credentials.
                    val up = FalTranscriber.httpsUrl(obj.optString("upload_url"))
                    val file = FalTranscriber.httpsUrl(obj.optString("file_url"))
                    if (up == null || file == null) {
                        runCatching { Log.e("FalTranscriber", "storage initiate returned a non-https URL") }
                        return null
                    }
                    Pair(up, file)
                }
            } catch (e: Exception) {
                runCatching { Log.e("FalTranscriber", "storage initiate failed", e) }
                return null
            }

        // PUT the bytes to the signed URL
        val putReq =
            Request.Builder()
                .url(uploadUrl)
                .put(wavData.toRequestBody("audio/wav".toMediaType()))
                .build()
        // Don't add Authorization to the signed URL.
        try {
            call(putReq, job).use { r ->
                if (!r.isSuccessful) {
                    val body = runCatching { HttpBodies.readCapped(r) }.getOrDefault("").take(500)
                    runCatching { Log.e("FalTranscriber", "storage PUT ${r.code}: $body") }
                    return null
                }
            }
        } catch (e: Exception) {
            runCatching { Log.e("FalTranscriber", "storage PUT failed", e) }
            return null
        }
        return fileUrl
    }

    override fun postJson(
        url: String,
        apiKey: String,
        json: String,
        job: FalTranscriber.FalJob,
    ): HttpReply {
        val req =
            Request.Builder()
                .url(url)
                .header("Authorization", "Key $apiKey")
                .post(json.toRequestBody("application/json".toMediaType()))
                .build()
        return call(req, job).use { r -> HttpReply(r.code, runCatching { HttpBodies.readCapped(r) }.getOrDefault("")) }
    }

    override fun get(
        url: String,
        apiKey: String,
        job: FalTranscriber.FalJob,
    ): HttpReply {
        val req = Request.Builder().url(url).header("Authorization", "Key $apiKey").get().build()
        return call(req, job).use { r -> HttpReply(r.code, runCatching { HttpBodies.readCapped(r) }.getOrDefault("")) }
    }

    override fun sleep(millis: Long) = Thread.sleep(millis)

    private fun call(
        req: Request,
        job: FalTranscriber.FalJob,
    ): okhttp3.Response {
        val call = client.newCall(req)
        job.attach(call)
        try {
            return call.execute()
        } finally {
            job.detach(call)
        }
    }
}

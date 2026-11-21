package com.julianrottenberg.verbatide

import android.content.Context
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class Model(
    val name: String,
    val archive: String,
    val sizeMb: Int,
    val quality: String,
    val recommended: Boolean = false,
    /**
     * Hex SHA-256 of the `.tar.bz2` archive. Null until the catalog carries
     * real hashes; [ModelDownloader] verifies the archive whenever it is set.
     */
    val sha256: String? = null,
    /** Exact download size when known, so the UI can show it before fetching. */
    val sizeBytes: Long? = null,
    /** Human string for the same thing, when "≈ 465 MB" reads better. */
    val sizeLabel: String? = null,
) {
    /** What the download prompt should show. */
    val displaySize: String
        get() =
            sizeLabel ?: sizeBytes?.let {
                if (it >= 1024 * 1024) {
                    String.format(Locale.US, "%.1f MB", it / (1024.0 * 1024.0))
                } else {
                    String.format(Locale.US, "%.0f kB", it / 1024.0)
                }
            } ?: "$sizeMb MB"
}

/*
 * The on-device models. sha256 and sizeBytes are those of the archives in the
 * k2-fsa/sherpa-onnx "asr-models" release: GitHub's published digest where it
 * has one, otherwise computed from a download on 2026-11-19. A mismatch means
 * the file changed upstream or in transit, and the archive is refused.
 */
val MODEL_CATALOG = listOf(
    Model(
        "Parakeet 110M", "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8",
        100, "English · fast and accurate", recommended = true,
        sha256 = "17f945007b52ccd8b7200ffc7c5652e9e8e961dfdf479cefcabd06cf5703630b",
        sizeBytes = 104_337_827,
    ),
    Model(
        "Parakeet 0.6B v3", "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
        465, "25 European languages, incl. German and French · most accurate, needs a recent phone",
        sha256 = "1495e91b59d7fc53ddca91f3431758ec99f8fa253fdb0e1e851be0f72b14b0f9",
        sizeBytes = 487_211_443,
    ),
    Model(
        "Whisper Base", "sherpa-onnx-whisper-base",
        198, "99 languages, detected automatically · slower",
        sha256 = "911b2083efd7c0dca2ac3b358b75222660dc09fb716d64fbfc417ba6c99ff3de",
        sizeBytes = 207_557_382,
    ),
    Model(
        "Whisper Base (English)", "sherpa-onnx-whisper-base.en",
        199, "English · slower",
        sha256 = "475bc7052ce299c007f6d5d5407ba8601f819a2867f6eecee510ed17df581542",
        sizeBytes = 208_576_005,
    ),
    Model(
        "Moonshine Tiny", "sherpa-onnx-moonshine-tiny-en-int8",
        103, "English · fastest, less accurate",
        sha256 = "d5fe6ec4334fef36255b2a4010412cad4c007e33103fec62fb5d17cad88086f2",
        sizeBytes = 107_600_538,
    ),
)

/** The 25 languages Parakeet 0.6B v3 transcribes (ISO 639-1). */
private val PARAKEET_V3_LANGUAGES =
    setOf(
        "bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it",
        "lv", "lt", "mt", "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk",
    )

/**
 * The model to offer first for a phone in [language]: the small English
 * model for English, the European model where it covers the language, and
 * multilingual Whisper otherwise. Home's one-tap setup uses this.
 */
fun recommendedModel(language: String): Model {
    val lang = language.lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
    val archive =
        when (lang) {
            "en" -> "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8"
            in PARAKEET_V3_LANGUAGES -> "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
            else -> "sherpa-onnx-whisper-base"
        }
    return MODEL_CATALOG.first { it.archive == archive }
}

sealed class DownloadState {
    data class Downloading(val progress: Float) : DownloadState()
    object Extracting : DownloadState()
    object Done : DownloadState()
    /**
     * [message] is for the log (English, technical); [reason] picks what the
     * user is told, in their language. [resumable]: the partial file was kept.
     */
    data class Error(
        val message: String,
        val reason: Reason = Reason.OTHER,
        val resumable: Boolean = false,
        val neededMb: Long = 0,
        val freeMb: Long = 0,
    ) : DownloadState() {
        enum class Reason { NO_SPACE, CANCELLED, NETWORK, VERIFY, OTHER }
    }
}

object ModelDownloader {
    private const val BASE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"

    /**
     * Written inside the model directory only after extraction succeeded. A
     * directory without it is either a legacy install (adopted on first check)
     * or the leftovers of a killed process, which must not count as usable.
     */
    internal const val MARKER = ".complete"

    // Replaceable so tests can answer a download without a network.
    @androidx.annotation.VisibleForTesting
    internal var client: okhttp3.OkHttpClient = Http.client(readSeconds = 60, writeSeconds = 15)

    fun modelDir(ctx: Context, model: Model) = File(ctx.filesDir, "models/${model.archive}")

    fun modelsDir(ctx: Context) = File(ctx.filesDir, "models")

    fun isInstalled(ctx: Context, model: Model) = isInstalled(modelsDir(ctx), model)

    /**
     * A model is installed when every file the recognizer needs is present.
     * The completion marker records a verified install (written after the
     * archive's hash check and extraction); it is not enough on its own, so a
     * directory whose files were removed later does not count. A complete
     * directory from before markers existed gets one.
     */
    internal fun isInstalled(modelsDir: File, model: Model): Boolean {
        val dir = File(modelsDir, model.archive)
        if (!looksComplete(dir)) return false
        val marker = File(dir, MARKER)
        if (!(marker.isFile && runCatching { marker.readText().trim() }.getOrDefault("") == model.archive)) {
            runCatching { marker.writeText(model.archive) }
        }
        return true
    }

    /**
     * What [LocalTranscriber.detectModelConfig] needs to build a recognizer:
     * the token table plus one complete set of graphs. The exact names differ
     * per model family, so this checks the same families instead of accepting
     * any stray `.onnx` file — a killed extraction often stops after the first
     * one and must not be adopted as working.
     */
    internal fun looksComplete(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val names = dir.listFiles()?.filter { it.isFile }?.map { it.name } ?: return false
        return ModelFiles.looksComplete(names)
    }

    /**
     * Download and extract a model. Callbacks fire on a background thread.
     *
     * A second call for the same model attaches to the running download and
     * immediately receives its current state instead of starting another write
     * into the same paths.
     */
    fun download(ctx: Context, model: Model, onState: (DownloadState) -> Unit) {
        val storage = ctx.getSystemService(android.os.storage.StorageManager::class.java)
        // Allocatable bytes count space the system can free (other apps'
        // caches), which plain usableSpace misses on a nearly full phone.
        val freeBytes = { dir: File ->
            runCatching { storage.getAllocatableBytes(storage.getUuidForPath(dir)) }.getOrDefault(-1L)
        }
        val started =
            download(model, modelsDir(ctx), ctx.cacheDir, onState, async = true, freeBytes = freeBytes) { url, dest, progress ->
                downloadFile(url, dest, progress, jobs[model.archive])
            }
        // Keep the process alive until it is done, even if the user leaves.
        if (started) ModelDownloadService.start(ctx.applicationContext, model)
    }

    /**
     * Listens to a download already running, receiving its current state at
     * once. False when there is none (it finished or never started).
     */
    fun attach(
        model: Model,
        onState: (DownloadState) -> Unit,
    ): Boolean {
        val running = synchronized(jobsLock) { jobs[model.archive] } ?: return false
        val snapshot = synchronized(running) {
            running.listeners += onState
            running.last
        }
        runCatching { onState(snapshot) }
        return true
    }

    /**
     * Stops a running download. The partial file is kept, so starting the
     * download again resumes where it stopped.
     */
    fun cancel(model: Model) {
        jobs[model.archive]?.let { job ->
            job.cancelled = true
            job.call?.cancel()
        }
    }

    /**
     * Space a download needs: the archive plus the extracted model (sherpa
     * archives are bz2, roughly 1.5x when unpacked), with some headroom.
     */
    internal fun bytesNeeded(model: Model): Long = (model.sizeBytes ?: model.sizeMb * 1024L * 1024L) * 3

    /** Returns true when this call started the work, false when it attached. */
    internal fun download(
        model: Model,
        modelsDir: File,
        cacheDir: File,
        onState: (DownloadState) -> Unit,
        async: Boolean = true,
        freeBytes: (File) -> Long = { -1L },
        fetch: (url: String, dest: File, onProgress: (Float) -> Unit) -> Unit,
    ): Boolean {
        val job =
            synchronized(jobsLock) {
                val running = jobs[model.archive]
                if (running != null) {
                    val snapshot = synchronized(running) { running.listeners += onState; running.last }
                    runCatching { onState(snapshot) }
                    return false
                }
                DownloadJob()
                    .also {
                        it.listeners += onState
                        jobs[model.archive] = it
                    }
            }
        val work = {
            runDownload(model, modelsDir, cacheDir, job, freeBytes, fetch)
        }
        if (async) Workers.run("model-download-${model.archive}", work) else work()
        return true
    }

    fun delete(ctx: Context, model: Model) = modelDir(ctx, model).deleteRecursively()

    private fun runDownload(
        model: Model,
        modelsDir: File,
        cacheDir: File,
        job: DownloadJob,
        freeBytes: (File) -> Long,
        fetch: (String, File, (Float) -> Unit) -> Unit,
    ) {
        // A partial download survives a dropped connection and is resumed by
        // the next attempt (see downloadFile); it is deleted once installed or
        // once it failed verification.
        val tmpFile = File(cacheDir, "${model.archive}.tar.bz2.part")
        var keepPartial = false
        try {
            if (isInstalled(modelsDir, model)) {
                emit(job, DownloadState.Done)
                return
            }
            val needed = bytesNeeded(model) - (if (tmpFile.isFile) tmpFile.length() else 0L)
            // -1 means unknown (tests, or the system could not say): don't block.
            val free = freeBytes(cacheDir)
            if (free in 0 until needed) throw NotEnoughSpace(needed / (1024 * 1024), free / (1024 * 1024))
            val url = "$BASE_URL/${model.archive}.tar.bz2"
            try {
                fetch(url, tmpFile) { progress -> emit(job, DownloadState.Downloading(progress)) }
            } catch (e: IOException) {
                keepPartial = true
                throw e
            }
            emit(job, DownloadState.Extracting)
            install(tmpFile, modelsDir, model).getOrThrow()
            emit(job, DownloadState.Done)
        } catch (e: Exception) {
            val resumable = keepPartial && tmpFile.length() > 0
            val message = e.message ?: e.javaClass.simpleName
            val reason =
                when {
                    e is NotEnoughSpace -> DownloadState.Error.Reason.NO_SPACE
                    job.cancelled || message == "Download cancelled" -> DownloadState.Error.Reason.CANCELLED
                    "mismatch" in message || "incomplete" in message -> DownloadState.Error.Reason.VERIFY
                    e is IOException -> DownloadState.Error.Reason.NETWORK
                    else -> DownloadState.Error.Reason.OTHER
                }
            val space = e as? NotEnoughSpace
            emit(job, DownloadState.Error(message, reason, resumable, space?.neededMb ?: 0, space?.freeMb ?: 0))
        } finally {
            if (!keepPartial) tmpFile.delete()
            synchronized(jobsLock) { jobs.remove(model.archive) }
        }
    }

    /**
     * Extracts into a temporary sibling directory and renames the finished
     * directory into place, so a crash (or a bad archive) never leaves a
     * half-written model where [isInstalled] would call it usable.
     */
    internal fun install(
        archive: File,
        modelsDir: File,
        model: Model,
        expectedSha256: String? = model.sha256,
    ): Result<Unit> {
        // Sibling of models/, not a child: LocalTranscriber.availableModels()
        // treats every directory under models/ as a model, and a staging
        // directory left by a crash must never be offered as one.
        cleanupStaging(modelsDir, model)
        val stagingParent = modelsDir.absoluteFile.parentFile ?: modelsDir
        val staging = File(stagingParent, ".model-staging-${model.archive}-${System.nanoTime()}")
        try {
            // Size first: cheap, and a truncated download is the common failure.
            val expectedSize = model.sizeBytes
            if (expectedSize != null && archive.length() != expectedSize) {
                val got = archive.length()
                archive.delete()
                return Result.failure(IOException("Size mismatch for ${model.archive}: expected $expectedSize bytes, got $got"))
            }
            if (expectedSha256 != null) {
                val actual = sha256(archive)
                if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                    // A corrupt or swapped archive must not stay around for a retry.
                    archive.delete()
                    return Result.failure(
                        IOException("SHA-256 mismatch for ${model.archive}: expected $expectedSha256, got $actual"),
                    )
                }
            }
            modelsDir.mkdirs()
            staging.mkdirs()
            extractTarBz2(archive, staging)
            val extracted = File(staging, model.archive)
            val content = if (extracted.isDirectory) extracted else staging
            if (!looksComplete(content)) {
                return Result.failure(IOException("Archive for ${model.archive} is incomplete"))
            }
            File(content, MARKER).writeText(model.archive)
            val target = File(modelsDir, model.archive)
            // Only a leftover partial directory can be here: a complete one makes
            // download() return early. Drop it before the atomic rename.
            if (target.exists()) target.deleteRecursively()
            Files.move(content.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return Result.success(Unit)
        } catch (e: Exception) {
            return Result.failure(e)
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun cleanupStaging(
        modelsDir: File,
        model: Model,
    ) {
        val parent = modelsDir.absoluteFile.parentFile ?: return
        val prefix = ".model-staging-${model.archive}-"
        parent
            .listFiles()
            ?.filter { it.isDirectory && it.name.startsWith(prefix) }
            ?.forEach { runCatching { it.deleteRecursively() } }
    }

    /** Hex SHA-256 of a file, for catalog verification. */
    internal fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }

    /** Downloads [url] to [dest], resuming from [dest]'s length when the server supports ranges. */
    private fun downloadFile(
        url: String,
        dest: File,
        onState: (Float) -> Unit,
        job: DownloadJob? = null,
    ) {
        val have = if (dest.isFile) dest.length() else 0L
        val request =
            Request
                .Builder()
                .url(url)
                .apply { if (have > 0) header("Range", "bytes=$have-") }
                .build()
        val call = client.newCall(request)
        job?.call = call
        if (job?.cancelled == true) throw IOException("Download cancelled")
        call.execute().use { response ->
            // 416: the partial file is already complete (or invalid); let
            // verification decide rather than downloading it again.
            if (response.code == 416 && have > 0) return
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty response")
            val resumed = response.code == 206 && have > 0
            var downloaded = if (resumed) have else 0L
            val total = body.contentLength().let { if (it > 0) it + downloaded else -1L }

            body.byteStream().use { src ->
                FileOutputStream(dest, resumed).use { dst ->
                    val buf = ByteArray(16384)
                    var n: Int
                    while (src.read(buf).also { n = it } != -1) {
                        if (job?.cancelled == true) throw IOException("Download cancelled")
                        dst.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) onState(downloaded.toFloat() / total)
                    }
                }
            }
        }
    }

    /** Extract tar.bz2 to outDir. Validates paths to prevent traversal (Zip Slip). */
    fun extractTarBz2(archive: File, outDir: File) {
        outDir.mkdirs()
        val canonicalOutDir = outDir.canonicalFile
        val bzIn = BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)))
        TarArchiveInputStream(bzIn).use { tar ->
            generateSequence { tar.nextEntry }.forEach { entry ->
                // lgtm[java/zipslip] — canonicalFile + startsWith check below sanitizes entry.name
                val dest = File(canonicalOutDir, entry.name).canonicalFile
                require(dest.toPath().startsWith(canonicalOutDir.toPath())) {
                    "Path traversal: ${entry.name}"
                }
                if (entry.isDirectory) dest.mkdirs()
                else {
                    dest.parentFile?.mkdirs()
                    FileOutputStream(dest).use { tar.copyTo(it) }
                }
            }
        }
    }

    // One entry per model archive that is currently downloading.
    private class DownloadJob {
        val listeners = ArrayList<(DownloadState) -> Unit>()
        var last: DownloadState = DownloadState.Downloading(0f)

        @Volatile var cancelled = false

        @Volatile var call: okhttp3.Call? = null
    }

    private val jobs = ConcurrentHashMap<String, DownloadJob>()
    private val jobsLock = Any()

    private fun emit(
        job: DownloadJob,
        state: DownloadState,
    ) {
        // Copy under the lock, invoke outside it: a listener that starts another
        // download must not deadlock against jobsLock.
        val listeners = synchronized(job) {
            job.last = state
            job.listeners.toList()
        }
        listeners.forEach { runCatching { it(state) } }
    }
}

/** The phone lacks room for the archive plus the extracted model. */
internal class NotEnoughSpace(
    val neededMb: Long,
    val freeMb: Long,
) : IllegalStateException("Not enough free space: needs about $neededMb MB, $freeMb MB free")

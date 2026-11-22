package com.julianrottenberg.verbatide

import android.content.Context
import java.io.File

/**
 * Optional per-dictation audio, kept so a bad transcript can be re-run without
 * recording again.
 *
 * One WAV per entry rather than an append-only blob: retention deletes arbitrary
 * entries, and rewriting a growing file on every prune would be worse than a
 * directory of small files. 16 kHz mono 16-bit is 32 kB/s, so a 10 s dictation is
 * ~320 kB and the default cap of 50 files is ~16 MB at typical lengths.
 *
 * Files live in filesDir (app-private, no permission). New recordings are
 * written as `<id>.wav.enc`: the WAV sealed in 64 KiB AES-256-GCM segments
 * under the local data key ([LocalDataCrypto]), each bound to its position, to
 * whether it is the last, and to the entry's id (layout in [RecordingFormat]), so
 * a truncated, reordered or changed file, or one renamed to another entry's id,
 * does not open. Files written before that (`<id>.wav`) stay readable, and so do
 * the plain files on a phone without a working encrypted store, where new
 * recordings are written plain once the user agreed to that ([LocalData.allowPlain]). The WAV header and the PCM are written straight
 * into the sealing stream, which holds one segment at a time: no plaintext copy
 * of the audio is ever on disk. Re-transcription reads into memory once, exactly
 * the plaintext size; playback decrypts only the segments it plays
 * ([openSource]). Backups are off app-wide (`android:allowBackup="false"`), so
 * the files never leave the device.
 */
object RecordingStore {
    const val KEY_KEEP_AUDIO = "keep_audio"
    const val KEY_KEEP_MAX = "keep_audio_max"
    const val DEF_KEEP_AUDIO = false
    const val DEF_KEEP_MAX = 50
    const val MAX_KEEP = 500

    private const val DIR = "recordings"
    private const val PLAIN_EXT = ".wav"
    private const val SEALED_EXT = ".wav.enc"

    /**
     * WAVs written for dictations still in flight. A prune can run between the
     * file write and the history append (an earlier entry's syncAudio, retention
     * in MainActivity) — without this it deletes the audio of the live dictation.
     */
    private val inFlight = java.util.Collections.synchronizedSet(HashSet<String>())

    fun registerInFlight(id: String) {
        if (id.isNotBlank()) inFlight.add(id)
    }

    fun releaseInFlight(id: String) {
        if (id.isNotBlank()) inFlight.remove(id)
    }

    /** A copy, so prune never iterates while a dictation mutates the live set. */
    private fun inFlightSnapshot(): Set<String> =
        synchronized(inFlight) {
            HashSet(inFlight)
        }

    fun enabled(prefs: android.content.SharedPreferences): Boolean = prefs.getBoolean(KEY_KEEP_AUDIO, DEF_KEEP_AUDIO)

    fun maxFiles(prefs: android.content.SharedPreferences): Int = prefs.getInt(KEY_KEEP_MAX, DEF_KEEP_MAX).coerceIn(1, MAX_KEEP)

    fun dir(ctx: Context): File = File(ctx.filesDir, DIR).apply { mkdirs() }

    /** The file that holds [id]'s audio: the sealed one when there is one, else the plain one (which may not exist). */
    fun fileFor(
        ctx: Context,
        id: String,
    ): File =
        File(dir(ctx), "$id$SEALED_EXT").takeIf { it.isFile } ?: File(dir(ctx), "$id$PLAIN_EXT")

    fun exists(
        ctx: Context,
        id: String,
    ): Boolean = id.isNotBlank() && fileFor(ctx, id).isFile

    /** Keeps [wav] (a whole WAV file) as recording [id]. Returns the id, or null when writing failed. */
    fun save(
        ctx: Context,
        id: String,
        wav: ByteArray,
    ): String? = write(ctx, id) { it.write(wav) }

    /**
     * Keeps [pcm] as recording [id], with its WAV header written ahead of it;
     * no joined copy is made. With [sealedOnly], nothing is written (null)
     * where it could only be stored plain.
     */
    fun savePcm(
        ctx: Context,
        id: String,
        pcm: ByteArray,
        sealedOnly: Boolean = false,
    ): String? = write(ctx, id, sealedOnly) { WavWriter.writeTo(it, pcm) }

    /**
     * Writes one recording through a temp file and a rename. Sealed when the
     * local data key is available, plain when this phone has no encrypted
     * store; nothing is written (null) while sealed data exists but its key
     * cannot be used right now, because a plain file must not sit next to it.
     */
    private fun write(
        ctx: Context,
        id: String,
        sealedOnly: Boolean = false,
        body: (java.io.OutputStream) -> Unit,
    ): String? {
        val crypto: LocalDataCrypto?
        when (val access = LocalData.access(ctx)) {
            is LocalData.Access.Ready -> crypto = access.crypto
            // Plain only where the user agreed to it, and never for sealedOnly.
            LocalData.Access.Plain -> if (sealedOnly || !LocalData.plainAllowed(ctx)) return null else crypto = null
            LocalData.Access.Unavailable -> return null
        }
        val ext = if (crypto != null) SEALED_EXT else PLAIN_EXT
        val directory = dir(ctx)
        val tmp = File(directory, "$id$ext.tmp")
        return try {
            java.io.FileOutputStream(tmp).buffered().use { file ->
                val out = crypto?.sealingStream(file, id) ?: file
                body(out)
                // Closing the sealing stream writes the tag; closing the
                // buffered file after it flushes everything.
                out.close()
            }
            val out = File(directory, "$id$ext")
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
            id
        } catch (_: Exception) {
            runCatching { tmp.delete() }
            null
        }
    }

    fun delete(
        ctx: Context,
        id: String,
    ) {
        if (id.isBlank()) return
        try {
            File(dir(ctx), "$id$SEALED_EXT").delete()
            File(dir(ctx), "$id$PLAIN_EXT").delete()
        } catch (_: Exception) {
        }
    }

    /** The whole WAV of [id], decrypted in memory; null when it is missing or does not open. */
    fun read(
        ctx: Context,
        id: String,
    ): ByteArray? =
        try {
            val file = fileFor(ctx, id).takeIf { it.isFile }
            when {
                file == null -> null
                file.name.endsWith(SEALED_EXT) ->
                    (LocalData.access(ctx) as? LocalData.Access.Ready)?.crypto?.openRecording(file, id)
                else -> file.readBytes()
            }
        } catch (_: Exception) {
            null
        }

    /**
     * [id]'s audio for random access (playback), or null when it is missing or
     * does not open. Sealed audio is decrypted segment by segment as it is read.
     * The caller closes it.
     */
    internal fun openSource(
        ctx: Context,
        id: String,
    ): RecordingSource? =
        try {
            val file = fileFor(ctx, id).takeIf { it.isFile }
            when {
                file == null -> null
                file.name.endsWith(SEALED_EXT) -> (LocalData.access(ctx) as? LocalData.Access.Ready)?.crypto?.openSource(file, id)
                else -> PlainRecording(file)
            }
        } catch (_: Exception) {
            null
        }

    /** True when at least one sealed recording is on disk. */
    internal fun hasSealedFiles(ctx: Context): Boolean =
        runCatching { dir(ctx).listFiles()?.any { it.isFile && it.name.endsWith(SEALED_EXT) } ?: false }.getOrDefault(false)

    fun bytesUsed(ctx: Context): Long =
        try {
            dir(ctx).listFiles()?.sumOf { it.length() } ?: 0L
        } catch (_: Exception) {
            0L
        }

    fun count(ctx: Context): Int =
        try {
            dir(ctx).listFiles()?.count { it.isFile && idOf(it.name) != null } ?: 0
        } catch (_: Exception) {
            0
        }

    /**
     * Deletes kept recordings no history entry refers to. Reads the history;
     * call off the main thread. Does nothing when the history cannot be read,
     * since every recording would then look unreferenced.
     */
    fun sweepOrphans(ctx: Context) {
        if (count(ctx) == 0) return
        val entries = HistoryManager.loadOrNull(ctx) ?: return
        val ids = entries.mapNotNull { it.recording.takeIf { id -> id.isNotBlank() } }
        prune(ctx, ids, maxFiles(AppPrefs.of(ctx)))
    }

    /** Ids of the recordings that actually exist on disk. */
    fun existingIds(ctx: Context): Set<String> =
        dir(ctx).listFiles()?.filter { it.isFile }?.mapNotNull { idOf(it.name) }?.toSet().orEmpty()

    /** The recording id a file name stands for (either extension), or null for any other file. */
    private fun idOf(name: String): String? =
        when {
            name.endsWith(SEALED_EXT) -> name.removeSuffix(SEALED_EXT)
            name.endsWith(PLAIN_EXT) -> name.removeSuffix(PLAIN_EXT)
            else -> null
        }

    /**
     * Deletes files that no entry in [keepIds] references, then the oldest
     * ones beyond [maxFiles]. Called after a history append or delete so the
     * two never drift.
     */
    fun prune(
        ctx: Context,
        keepIds: Collection<String>,
        maxFiles: Int,
    ) = pruneDir(dir(ctx), keepIds, maxFiles)

    /** Directory-level core, so retention is testable without a Context. */
    fun pruneDir(
        dir: File,
        keepIds: Collection<String>,
        maxFiles: Int,
    ) {
        val keep = (keepIds.filter { it.isNotBlank() } + inFlightSnapshot()).toSet()
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        // Half-written files from an interrupted save belong to no entry; sweep them.
        files.filter { it.name.endsWith(".tmp") }.forEach { runCatching { it.delete() } }
        val wavs = files.filter { idOf(it.name) != null }
        val referenced = wavs.filter { idOf(it.name) in keep }
        (wavs - referenced.toSet()).forEach { runCatching { it.delete() } }
        referenced.sortedByDescending { it.lastModified() }.drop(maxFiles.coerceAtLeast(0)).forEach { runCatching { it.delete() } }
    }

    /** Deletes every kept recording. True when none is left. */
    fun clear(ctx: Context): Boolean {
        val d = runCatching { dir(ctx) }.getOrNull() ?: return false
        val files = runCatching { d.listFiles() }.getOrNull() ?: return !d.exists()
        files.forEach { runCatching { it.delete() } }
        return files.none { runCatching { it.exists() }.getOrDefault(true) }
    }
}

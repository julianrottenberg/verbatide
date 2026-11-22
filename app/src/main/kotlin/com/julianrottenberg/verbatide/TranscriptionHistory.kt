package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * One dictation in the history (JSON Lines, see [HistoryManager]).
 *
 * Defaults: enabled, 50 MB cap OR 90 days, whichever fires first; oldest
 * entries are dropped. The user can set max MB (0 = unlimited) and max days
 * (0 = keep forever) independently, plus clear-all. Stored at
 * filesDir/transcription_history.json, one AES-GCM sealed line per entry (see
 * [HistoryCodec]); search runs over the loaded entries, which is enough at
 * these caps, so there is no database.
 */
data class HistoryEntry(
    val ts: Long,
    val text: String,
    val provider: String,
    val lang: String? = null,
    /** STT model that produced [text]. */
    val model: String = "",
    /** 0 = the primary provider answered; N = the (N+1)th entry of the chain. */
    val fallbackDepth: Int = 0,
    /** True when a cleanup pass ran and [text] is its output. */
    val cleaned: Boolean = false,
    val cleanupProvider: String = "",
    val cleanupModel: String = "",
    val reasoning: String = "",
    /** Wall-clock milliseconds per stage; 0 when the stage did not run. */
    val sttMs: Long = 0,
    val cleanupMs: Long = 0,
    /** Raw STT output, kept only when cleanup replaced it, so a better cleanup can be re-run. */
    val rawText: String = "",
    /** Why the pipeline degraded (timeout, quota, cleanup failed). Blank on success. */
    val failure: String = "",
    /** Identifier of the saved WAV under filesDir/recordings, blank when audio was not kept. */
    val recording: String = "",
    /** Audio length in milliseconds, so re-transcription does not re-parse the WAV. */
    val durMs: Int = 0,
    /**
     * When the audio goes (wall clock), for audio kept only so a failed
     * dictation can be retried while Keep recordings is off. 0: the audio
     * follows Keep recordings and the history's own retention.
     */
    val audioUntil: Long = 0,
) {
    /** One-line summary used under the timestamp in the history list. */
    fun summarize(): String {
        val stt =
            buildString {
                append(provider.ifBlank { "unknown" })
                if (model.isNotBlank()) append(" · ").append(model)
                if (fallbackDepth > 0) append(" (fallback #").append(fallbackDepth).append(")")
            }
        val parts = mutableListOf(stt)
        if (cleaned) {
            parts += "cleaned by " + cleanupProvider.ifBlank { "?" } +
                (if (cleanupModel.isNotBlank()) " · $cleanupModel" else "") +
                (if (reasoning.isNotBlank()) " · $reasoning" else "")
        }
        if (failure.isNotBlank()) parts += "⚠︎ $failure"
        if (recording.isNotBlank()) parts += "audio kept"
        if (sttMs > 0) parts += "${sttMs / 1000.0}s stt"
        if (cleanupMs > 0) parts += "${cleanupMs / 1000.0}s cleanup"
        lang?.takeIf { it.isNotBlank() }?.let { parts += it }
        return parts.joinToString(" · ")
    }
}

object HistoryManager {
    const val KEY_HISTORY_ENABLED = "history_enabled"
    const val KEY_HISTORY_MAX_MB = "history_max_mb"
    const val KEY_HISTORY_MAX_DAYS = "history_max_days"
    const val DEF_HISTORY_ENABLED = true
    const val DEF_MAX_MB = 50
    const val DEF_MAX_DAYS = 90

    /** History opens with this many entries; scrolling to the end loads the next page. */
    const val PAGE_SIZE = 100

    /** A search shows at most this many matches, the newest. */
    const val SEARCH_LIMIT = 500

    private const val READ_BLOCK = 64 * 1024
    private const val NEWLINE = '\n'.code.toByte()

    // The name predates the JSON Lines format; kept so upgrades find the file.
    private const val FILENAME = "transcription_history.json"
    private const val KEY_COMPACTED_AT = "history_compacted_at"

    /** The earliest [HistoryEntry.audioUntil] still on disk, 0 when none: checked without reading History. */
    const val KEY_RETRY_AUDIO_DUE = "retry_audio_due"
    private const val COMPACT_INTERVAL_MS = 12 * 3600_000L
    private const val CORRUPT_SUFFIX = ".corrupt"
    private const val MAX_RECOVERY_BYTES = 1024L * 1024L
    private const val TEMP_SUFFIX = ".tmp"
    private const val LOCKED_SUFFIX = ".locked"

    fun historyFile(ctx: Context): File = File(ctx.filesDir, FILENAME)

    /**
     * Every file this feature may create. Clear and the backup rules must use
     * this list instead of guessing: a `.corrupt` sidecar that nobody deletes
     * keeps the transcripts the user just asked to wipe.
     */
    fun files(ctx: Context): List<File> = filesFor(historyFile(ctx))

    internal fun filesFor(main: File): List<File> =
        listOf(
            main,
            File(main.parentFile, main.name + CORRUPT_SUFFIX),
            File(main.parentFile, main.name + TEMP_SUFFIX),
        ) + lockedFiles(main)

    /** Histories set aside because their key was lost; reads ignore them, Delete all removes them. */
    internal fun lockedFiles(main: File): List<File> =
        main.parentFile
            ?.listFiles { f -> f.name == main.name + LOCKED_SUFFIX || f.name.startsWith(main.name + LOCKED_SUFFIX + "-") }
            ?.toList()
            .orEmpty()

    /**
     * Moves a history that holds sealed lines out of the way, untouched, when
     * its key is gone. False when there was nothing sealed in it (a plain
     * history stays where it is, to be encrypted by the migration) or the move
     * failed. Called by [LocalData], without the history lock: it runs before
     * any codec exists, so no other call can be using the file.
     */
    internal fun setAside(file: File): Boolean {
        if (!hasSealedLines(file)) return false
        var target = File(file.parentFile, file.name + LOCKED_SUFFIX)
        var n = 2
        while (target.exists()) target = File(file.parentFile, file.name + LOCKED_SUFFIX + "-" + n++)
        return runCatching { file.renameTo(target) }.getOrDefault(false)
    }

    internal fun hasSealedLines(file: File): Boolean = runCatching { HistoryStore(file).hasLineStartingWith { HistoryCodec.isSealed(it) } }.getOrDefault(false)

    fun enabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_HISTORY_ENABLED, DEF_HISTORY_ENABLED)

    /** The codec for the data key as it is now; see [LocalData.access]. */
    private fun codecFor(ctx: Context): HistoryCodec =
        when (val access = LocalData.access(ctx)) {
            is LocalData.Access.Ready -> HistoryCodec.Sealed(access.crypto)
            LocalData.Access.Plain -> HistoryCodec.Plain
            LocalData.Access.Unavailable -> HistoryCodec.Locked
        }

    // The key the plain lines were last converted under; a new key (or a new
    // process) checks again, which is two small reads when there is nothing to do.
    @Volatile
    private var migratedUnder: Any? = null

    /**
     * The store for the history file. The first time a working key is
     * available it also converts older plain lines (and the pre-JSON-Lines
     * array) by one rewrite through the usual temp file, under the lock.
     */
    private fun store(
        ctx: Context,
        prefs: SharedPreferences? = null,
    ): HistoryStore {
        val codec = codecFor(ctx)
        val store = HistoryStore(historyFile(ctx), prefs, codec)
        if (codec is HistoryCodec.Sealed && migratedUnder !== codec.crypto) {
            synchronized(this) {
                if (migratedUnder !== codec.crypto) {
                    if (!store.hasPlainLines() || store.rewriteAll()) migratedUnder = codec.crypto
                }
            }
        }
        return store
    }

    /**
     * Bumped by [clear]. A dictation notes it when it starts; its entry is
     * written only if no "Delete all" happened in between, so a dictation
     * that was still in flight cannot bring a deleted history back.
     */
    private val epoch = java.util.concurrent.atomic.AtomicLong(0)

    fun epoch(): Long = epoch.get()

    /**
     * Appends [entry]. False when nothing was written: history is off, the
     * history was cleared since [startEpoch], or storage failed. The caller
     * then owns the entry's kept recording and must delete it.
     */
    fun append(
        ctx: Context,
        entry: HistoryEntry,
        startEpoch: Long? = null,
    ): Boolean {
        val prefs = AppPrefs.of(ctx)
        if (!enabled(prefs)) return false
        // Unencrypted only with the user's yes (Home asks); until then the
        // dictation works, but nothing new lands on disk in plain.
        if (LocalData.plainRefused(ctx)) return false
        synchronized(this) {
            if (startEpoch != null && startEpoch != epoch.get()) return false
            val store = store(ctx, prefs)
            val result = store.append(entry)
            if (result == null) {
                LogStore.add("history", "Couldn't save a dictation to history (storage error)")
                return false
            }
            if (result.tidySkipped) LogStore.add("history", "Couldn't read history to tidy it; will retry on the next dictation")
            // Prune recordings only against what is actually on disk. A plain
            // append doesn't read the file; it is read only when recordings
            // are over their cap.
            if (entry.audioUntil > 0 && entry.recording.isNotBlank()) noteRetryAudio(prefs, entry.audioUntil)
            syncAudio(ctx, prefs, result.kept) { store.loadOrNull() }
            return true
        }
    }

    private fun noteRetryAudio(
        prefs: SharedPreferences,
        until: Long,
    ) {
        val due = prefs.getLong(KEY_RETRY_AUDIO_DUE, 0L)
        if (due == 0L || until < due) prefs.edit().putLong(KEY_RETRY_AUDIO_DUE, until).apply()
    }

    /** Newest first. The on-disk order is the opposite; see [HistoryStore]. */
    fun load(ctx: Context): List<HistoryEntry> =
        synchronized(this) {
            try {
                store(ctx).load()
            } catch (_: Exception) {
                emptyList()
            }
        }

    /**
     * Deletes the history, its side files and every kept recording. True only
     * when none of them is left, so the screen never says "deleted" about
     * data that is still on the phone.
     */
    fun clear(ctx: Context): Boolean {
        // Same monitor as append/replace/remove: a clear that races an append used
        // to leave the file deleted but the audio referenced (or vice versa).
        synchronized(this) {
            epoch.incrementAndGet()
            AppPrefs.of(ctx).edit().remove(KEY_RETRY_AUDIO_DUE).apply()
            // Not just the main file: the corrupt sidecar is a full copy of
            // every transcript, and the temp file may hold the last few.
            val files = filesFor(historyFile(ctx))
            files.forEach { runCatching { it.delete() } }
            // The set-aside history the notice talks about is gone with them.
            LocalData.dismissLockedNotice(ctx)
            val historyGone = files.none { runCatching { it.exists() }.getOrDefault(true) }
            val audioGone = RecordingStore.clear(ctx)
            if (!historyGone || !audioGone) LogStore.add("history", "Delete all left files behind (history ${!historyGone}, recordings ${!audioGone})")
            return historyGone && audioGone
        }
    }

    /**
     * Applies retention if it is due, without waiting for the next dictation:
     * the History screen and the service call this, so "90 days" holds for a
     * history nobody adds to. Cheap when nothing is due (no read).
     */
    fun tidy(
        ctx: Context,
        now: Long = System.currentTimeMillis(),
    ) {
        synchronized(this) {
            try {
                expireRetryAudio(ctx, now)
                val prefs = AppPrefs.of(ctx)
                val store = store(ctx, prefs)
                val result = store.tidyIfDue(now) ?: return
                if (result.tidySkipped) LogStore.add("history", "Couldn't read history to tidy it; will retry later")
                if (result.kept != null) syncAudio(ctx, prefs, result.kept) { store.loadOrNull() }
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Deletes the audio kept only for a retry ([HistoryEntry.audioUntil])
     * once its time is up, and clears the entries' reference to it. The
     * files go first: the audio must not outlive its day because the history
     * could not be rewritten just now. Reads History only when something is
     * due. Off the main thread.
     */
    fun expireRetryAudio(
        ctx: Context,
        now: Long = System.currentTimeMillis(),
    ) {
        synchronized(this) {
            val prefs = AppPrefs.of(ctx)
            val due = prefs.getLong(KEY_RETRY_AUDIO_DUE, 0L)
            if (due == 0L || due > now) return
            try {
                val store = store(ctx, prefs)
                val entries = store.loadOrNull() ?: return
                val expired = entries.filter { it.audioUntil in 1..now }
                expired.forEach { RecordingStore.delete(ctx, it.recording) }
                if (expired.isNotEmpty() && !store.update { if (it.audioUntil in 1..now) it.copy(recording = "", durMs = 0, audioUntil = 0) else it }) {
                    // The files are gone; the next check clears the references.
                    LogStore.add("history", "Deleted expired retry audio but couldn't update History; will retry")
                    return
                }
                val next = entries.filter { it.audioUntil > now && it.recording.isNotBlank() }.minOfOrNull { it.audioUntil }
                prefs.edit().apply { if (next == null) remove(KEY_RETRY_AUDIO_DUE) else putLong(KEY_RETRY_AUDIO_DUE, next) }.apply()
            } catch (_: Exception) {
            }
        }
    }

    /** When the next retry-only audio goes ([expireRetryAudio]), 0 when there is none. A prefs read. */
    fun retryAudioDue(ctx: Context): Long = AppPrefs.of(ctx).getLong(KEY_RETRY_AUDIO_DUE, 0L)

    /** Every entry, newest first; null when the history file could not be read. */
    fun loadOrNull(ctx: Context): List<HistoryEntry>? =
        synchronized(this) {
            try {
                store(ctx).loadOrNull()
            } catch (_: Exception) {
                null
            }
        }

    /** Number of entries; counts lines without parsing them (JSON Lines), or parses the old array format. */
    // The last count and the file state it was taken from: History reloads on
    // every resume, and counting a 50 MB file each time undid the paging.
    private var countCache: Triple<Long, Long, Int>? = null

    fun count(ctx: Context): Int =
        synchronized(this) {
            try {
                val f = historyFile(ctx)
                val length = f.length()
                val modified = f.lastModified()
                countCache?.let { (l, m, c) -> if (l == length && m == modified) return@synchronized c }
                store(ctx).count().also { countCache = Triple(length, modified, it) }
            } catch (_: Exception) {
                0
            }
        }

    /** The newest entry with text, read from the end of the file without loading the rest. */
    fun latest(ctx: Context): HistoryEntry? =
        synchronized(this) {
            try {
                store(ctx).latest()
            } catch (_: Exception) {
                null
            }
        }

    /** The newest entry with a kept recording. */
    fun latestWithRecording(ctx: Context): HistoryEntry? =
        synchronized(this) {
            try {
                store(ctx).latest { it.recording.isNotBlank() }
            } catch (_: Exception) {
                null
            }
        }

    /** One page of entries, newest first; see [HistoryStore.page]. */
    internal fun page(
        ctx: Context,
        skip: Int,
        limit: Int = PAGE_SIZE,
    ): HistoryStore.Page =
        try {
            store(ctx).page(skip, limit)
        } catch (_: Exception) {
            HistoryStore.Page(emptyList(), 0, false)
        }

    /**
     * Entries whose text, raw text or summary line contains [query], ignoring
     * case; the newest [limit]. Not under the history lock, so a long search
     * never delays saving a dictation.
     */
    internal fun search(
        ctx: Context,
        query: String,
        limit: Int = SEARCH_LIMIT,
        keepGoing: () -> Boolean = { true },
    ): HistoryStore.Found {
        val q = query.trim().lowercase(java.util.Locale.ROOT)
        if (q.isEmpty()) return HistoryStore.Found(emptyList(), false)
        return try {
            store(ctx).search(limit, keepGoing) { searchText(it).contains(q) }
        } catch (_: Exception) {
            HistoryStore.Found(emptyList(), false)
        }
    }

    /** What History search looks in, lower-cased. */
    fun searchText(e: HistoryEntry): String = (e.text + "\n" + e.rawText + "\n" + e.summarize()).lowercase(java.util.Locale.ROOT)

    fun bytesUsed(ctx: Context): Long =
        try {
            historyFile(ctx).length()
        } catch (_: Exception) {
            0L
        }

    /** Deletes the entry with [ts] and its audio. False when the file could not be rewritten: the entry is still there. */
    fun removeByTs(
        ctx: Context,
        ts: Long,
    ): Boolean =
        synchronized(this) {
            // JSON first: if the write fails the entry stays and so must its audio.
            val removed = store(ctx).removeByTs(ts) ?: return false
            removed.forEach { RecordingStore.delete(ctx, it.recording) }
            true
        }

    /**
     * Replaces the entry whose timestamp matches [ts], used after a re-run
     * cleanup or re-transcription. Returns false and writes nothing when the
     * entry is gone: a redo that finishes after the user deleted the entry or
     * cleared history must not bring it back.
     */
    fun replace(
        ctx: Context,
        ts: Long,
        entry: HistoryEntry,
    ): Boolean =
        synchronized(this) {
            store(ctx).replace(ts, entry)
        }

    /**
     * Keeps the audio directory in sync with the entries that survived retention.
     * Runs on every append: retention may have dropped entries whose WAVs are now
     * orphans, and a user who turned audio off expects the files gone.
     */
    private fun syncAudio(
        ctx: Context,
        prefs: SharedPreferences,
        compacted: List<HistoryEntry>?,
        load: () -> List<HistoryEntry>?,
    ) {
        val files = RecordingStore.count(ctx)
        if (!RecordingStore.enabled(prefs)) {
            // No recordings are kept, except a failed dictation's audio for
            // its day (audioUntil). That needs the entries; with none kept
            // there is nothing to read and every file goes. An unreadable
            // history keeps the files for the next append.
            if (files == 0) return
            if (prefs.getLong(KEY_RETRY_AUDIO_DUE, 0L) == 0L) {
                // prune, not clear: it spares a failed dictation's audio
                // that is being written and has no entry yet.
                RecordingStore.prune(ctx, emptyList(), RecordingStore.maxFiles(prefs))
                return
            }
            val entries = compacted ?: load() ?: return
            val now = System.currentTimeMillis()
            RecordingStore.prune(ctx, entries.filter { it.audioUntil > now }.map { it.recording }, RecordingStore.maxFiles(prefs))
            return
        }
        // Orphans appear only when retention dropped entries (compacted) or
        // when there are more files than the cap; otherwise nothing to do and
        // the history file isn't read at all.
        if (files == 0 || (compacted == null && files <= RecordingStore.maxFiles(prefs))) return
        // A history that could not be read lists nothing; pruning against it
        // would delete every kept recording. Leave them for the next append.
        val entries = compacted ?: load() ?: return
        val ids = entries.mapNotNull { it.recording.takeIf { id -> id.isNotBlank() } }
        RecordingStore.prune(ctx, ids, RecordingStore.maxFiles(prefs))
    }

    /**
     * The history file: one JSON object per line (JSON Lines), oldest first.
     *
     * Appending a dictation writes one line instead of rewriting the whole
     * file, so the cost no longer grows with the size of the history. The
     * whole file is rewritten only when it has to be: retention (size cap or
     * age, the age check at most twice a day), a delete, a replace, or the
     * one-time conversion of the old single-JSON-array format. A damaged line
     * (a write cut off by a crash) costs that line only, not the whole file;
     * damaged lines are kept in the `.corrupt` sidecar.
     *
     * Order is still a contract: retention drops from the front, so every
     * rewrite goes through [rewrite], which sorts ascending.
     */
    internal class HistoryStore(
        private val file: File,
        private val prefs: SharedPreferences? = null,
        private val codec: HistoryCodec = HistoryCodec.Plain,
    ) {
        /**
         * Result of an append: [kept] is set when retention rewrote the file;
         * [tidySkipped] when retention was due but the file could not be read.
         */
        data class Appended(
            val kept: List<HistoryEntry>?,
            val tidySkipped: Boolean = false,
        )

        /** Appends one entry; null if it could not be written. */
        fun append(
            entry: HistoryEntry,
            now: Long = System.currentTimeMillis(),
            maxBytes: Long = (prefs?.getInt(KEY_HISTORY_MAX_MB, DEF_MAX_MB) ?: DEF_MAX_MB) * 1024L * 1024L,
            maxDays: Int = prefs?.getInt(KEY_HISTORY_MAX_DAYS, DEF_MAX_DAYS) ?: DEF_MAX_DAYS,
        ): Appended? {
            synchronized(this) {
                if (!codec.writable) return null
                val legacy = isLegacyArray()
                if (!legacy && !appendLine(entry)) return null
                val ageDue = maxDays > 0 && now - lastCompactedAt() > COMPACT_INTERVAL_MS
                val sizeDue = maxBytes > 0 && file.length() > maxBytes
                if (!legacy && !ageDue && !sizeDue) return Appended(kept = null)
                // A read that failed is not an empty history: rewriting from it
                // would replace every dictation with this one. Skip the
                // compaction; the line appended above stays, and the next
                // append tries again.
                val read = readOldestFirst()
                if (read == null) return if (legacy) null else Appended(kept = null, tidySkipped = true)
                val all = read + if (legacy) listOf(entry) else emptyList()
                val kept = retain(all, now, maxBytes, maxDays)
                pruneRecoveryData(now, maxDays)
                if (!rewrite(kept)) return null
                prefs?.edit()?.putLong(KEY_COMPACTED_AT, now)?.apply()
                return Appended(kept)
            }
        }

        /**
         * Retention without a new entry: applied when it is due (the age
         * check at most twice a day, or the file over its cap), so entries
         * past the retention period go even when nothing is dictated. Null if
         * the rewrite failed.
         */
        fun tidyIfDue(
            now: Long = System.currentTimeMillis(),
            maxBytes: Long = (prefs?.getInt(KEY_HISTORY_MAX_MB, DEF_MAX_MB) ?: DEF_MAX_MB) * 1024L * 1024L,
            maxDays: Int = prefs?.getInt(KEY_HISTORY_MAX_DAYS, DEF_MAX_DAYS) ?: DEF_MAX_DAYS,
        ): Appended? {
            synchronized(this) {
                if (!file.isFile) return Appended(kept = null)
                val legacy = isLegacyArray()
                val ageDue = maxDays > 0 && now - lastCompactedAt() > COMPACT_INTERVAL_MS
                val sizeDue = maxBytes > 0 && file.length() > maxBytes
                if (!legacy && !ageDue && !sizeDue) return Appended(kept = null)
                val read = readOldestFirst() ?: return Appended(kept = null, tidySkipped = true)
                val kept = retain(read, now, maxBytes, maxDays)
                pruneRecoveryData(now, maxDays)
                if (!rewrite(kept)) return null
                prefs?.edit()?.putLong(KEY_COMPACTED_AT, now)?.apply()
                return Appended(kept)
            }
        }

        fun load(): List<HistoryEntry> = readOldestFirst().orEmpty().sortedByDescending { it.ts }

        /** Adds [entries] whose timestamps are new, applies retention, rewrites once. Null on failure. */
        fun merge(
            entries: List<HistoryEntry>,
            now: Long = System.currentTimeMillis(),
            maxBytes: Long = (prefs?.getInt(KEY_HISTORY_MAX_MB, DEF_MAX_MB) ?: DEF_MAX_MB) * 1024L * 1024L,
            maxDays: Int = prefs?.getInt(KEY_HISTORY_MAX_DAYS, DEF_MAX_DAYS) ?: DEF_MAX_DAYS,
        ): Int? {
            synchronized(this) {
                val existing = readOldestFirst() ?: return null
                val known = existing.mapTo(HashSet()) { it.ts }
                val added = entries.filter { known.add(it.ts) }
                if (added.isEmpty()) return 0
                val kept = retain(existing + added, now, maxBytes, maxDays)
                if (!rewrite(kept)) return null
                return added.count { a -> kept.any { it.ts == a.ts } }
            }
        }

        /** Like [load], but null when the file could not be read: for callers that delete what is not listed. */
        fun loadOrNull(): List<HistoryEntry>? = readOldestFirst()?.sortedByDescending { it.ts }

        fun count(): Int {
            if (!file.isFile) return 0
            if (isLegacyArray()) return readOldestFirst().orEmpty().size
            return file.bufferedReader().useLines { lines -> lines.count { it.isNotBlank() } }
        }

        /**
         * The newest entry that [accept]s (by default, one with text). Lines are
         * appended in time order, so the file is read backwards and parsing
         * stops at the first match: Home shows the last dictation without
         * reading 50 MB.
         */
        fun latest(accept: (HistoryEntry) -> Boolean = { it.text.isNotBlank() }): HistoryEntry? {
            if (!file.isFile || file.length() == 0L) return null
            if (isLegacyArray()) return load().firstOrNull(accept)
            var found: HistoryEntry? = null
            forEachLineFromEnd { line ->
                val e = parse(line)
                if (e != null && accept(e)) found = e
                found == null
            }
            return found
        }

        /** One page of entries; [lines] counts every line it consumed, damaged ones too. */
        data class Page(
            val entries: List<HistoryEntry>,
            val lines: Int,
            val hasMore: Boolean,
        )

        /**
         * Up to [limit] entries after the newest [skip] lines, newest first,
         * read backwards from the end of the file: opening History parses one
         * page, not the whole file. Counting from the end keeps the position
         * valid when retention trims the oldest entries; a dictation appended
         * in between shifts it by one, and the caller drops the repeat by
         * timestamp. No lock is needed: every rewrite replaces the file by
         * rename, so an open reader keeps the version it started with, and an
         * append caught half-written is skipped (see [forEachLineFromEnd]).
         */
        fun page(
            skip: Int,
            limit: Int,
        ): Page {
            if (!file.isFile || file.length() == 0L) return Page(emptyList(), 0, false)
            if (isLegacyArray()) {
                val all = load()
                val taken = all.drop(skip).take(limit)
                return Page(taken, taken.size, all.size > skip + limit)
            }
            val out = ArrayList<HistoryEntry>(limit)
            var seen = 0
            var more = false
            forEachLineFromEnd { line ->
                when {
                    seen < skip -> {
                        seen++
                        true
                    }
                    seen < skip + limit -> {
                        seen++
                        parse(line)?.let(out::add)
                        true
                    }
                    else -> {
                        more = true
                        false
                    }
                }
            }
            return Page(out, (seen - skip).coerceAtLeast(0), more)
        }

        /** Matches, newest first; [capped] when more matched than were returned. */
        data class Found(
            val entries: List<HistoryEntry>,
            val capped: Boolean,
        )

        /**
         * The newest [limit] entries that [matches], read backwards a line at a
         * time so only the matches are kept in memory. [keepGoing] lets a search
         * that a newer keystroke replaced stop early.
         */
        fun search(
            limit: Int,
            keepGoing: () -> Boolean = { true },
            matches: (HistoryEntry) -> Boolean,
        ): Found {
            if (!file.isFile || file.length() == 0L) return Found(emptyList(), false)
            if (isLegacyArray()) {
                val all = load().filter(matches)
                return Found(all.take(limit), all.size > limit)
            }
            val out = ArrayList<HistoryEntry>()
            var capped = false
            forEachLineFromEnd { line ->
                if (!keepGoing()) return@forEachLineFromEnd false
                val e = parse(line)
                if (e != null && matches(e)) {
                    if (out.size == limit) {
                        capped = true
                        return@forEachLineFromEnd false
                    }
                    out += e
                }
                true
            }
            out.sortByDescending { it.ts }
            return Found(out, capped)
        }

        private fun parse(line: String): HistoryEntry? = codec.decode(line)?.let { json -> runCatching { fromJson(JSONObject(json)) }.getOrNull() }

        /** True when the first or the last non-blank line satisfies [test]; two small reads. */
        fun hasLineStartingWith(test: (String) -> Boolean): Boolean {
            if (!file.isFile || file.length() == 0L) return false
            val first = file.bufferedReader().useLines { lines -> lines.firstOrNull { it.isNotBlank() } }
            if (first != null && test(first)) return true
            var last: String? = null
            forEachLineFromEnd { line ->
                last = line
                false
            }
            return last?.let(test) ?: false
        }

        /** True when a line, or the old single-array format, is still plain JSON. */
        fun hasPlainLines(): Boolean = isLegacyArray() || hasLineStartingWith { it.trimStart().startsWith("{") }

        /** Rewrites every readable entry through the codec (the conversion of plain lines to sealed ones). */
        fun rewriteAll(): Boolean =
            synchronized(this) {
                val all = readOldestFirst() ?: return false
                rewrite(all)
            }

        /**
         * Calls [visit] with each non-blank line, last line first, until it
         * returns false. Reads 64 KB blocks from the end; a line longer than a
         * block is carried over whole rather than split. A last line without
         * its newline is skipped: it is an append still being written (these
         * readers take no lock) or one a crash cut short.
         */
        private fun forEachLineFromEnd(visit: (String) -> Boolean) {
            java.io.RandomAccessFile(file, "r").use { raf ->
                var pos = raf.length()
                var carry = ByteArray(0)
                var dropUnfinished =
                    pos > 0 &&
                        run {
                            raf.seek(pos - 1)
                            raf.read() != NEWLINE.toInt()
                        }
                while (pos > 0) {
                    val start = maxOf(0L, pos - READ_BLOCK)
                    val buf = ByteArray((pos - start).toInt())
                    raf.seek(start)
                    raf.readFully(buf)
                    pos = start
                    val chunk = buf + carry
                    // Before the first newline may be the end of an earlier
                    // line: keep it for the next block, unless at file start.
                    val complete: ByteArray
                    if (start > 0) {
                        val firstNl = chunk.indexOf(NEWLINE)
                        if (firstNl < 0) {
                            carry = chunk
                            continue
                        }
                        complete = chunk.copyOfRange(firstNl + 1, chunk.size)
                        carry = chunk.copyOfRange(0, firstNl)
                    } else {
                        complete = chunk
                        carry = ByteArray(0)
                    }
                    var lines = String(complete, Charsets.UTF_8).split('\n')
                    if (dropUnfinished) {
                        lines = lines.dropLast(1)
                        dropUnfinished = false
                    }
                    for (line in lines.asReversed()) {
                        if (line.isNotBlank() && !visit(line)) return
                    }
                }
            }
        }

        /** The removed entries, or null if the file could not be written. */
        fun removeByTs(ts: Long): List<HistoryEntry>? {
            synchronized(this) {
                val all = readOldestFirst() ?: return null
                val removed = all.filter { it.ts == ts }
                if (removed.isEmpty()) return removed
                return if (rewrite(all.filter { it.ts != ts })) removed else null
            }
        }

        /** Rewrites every entry through [change]. False when the file could not be read or written. */
        fun update(change: (HistoryEntry) -> HistoryEntry): Boolean {
            synchronized(this) {
                val all = readOldestFirst() ?: return false
                return rewrite(all.map(change))
            }
        }

        /** True when an entry with [ts] existed and was replaced. */
        fun replace(
            ts: Long,
            entry: HistoryEntry,
        ): Boolean {
            synchronized(this) {
                val all = readOldestFirst() ?: return false
                if (all.none { it.ts == ts }) return false
                return rewrite(all.filter { it.ts != ts } + entry)
            }
        }

        fun clear() {
            synchronized(this) { filesFor(file).forEach { it.delete() } }
        }

        /** Age and size retention; drops from the oldest end. */
        private fun retain(
            entries: List<HistoryEntry>,
            now: Long,
            maxBytes: Long,
            maxDays: Int,
        ): List<HistoryEntry> {
            val cutoff = if (maxDays > 0) now - maxDays * 24L * 3600_000L else Long.MIN_VALUE
            var kept = entries.filter { it.ts >= cutoff }.sortedBy { it.ts }
            if (maxBytes > 0) {
                // Trim to 90% of the cap, not just under it: trimming to the
                // cap left the file one dictation short of it, so every later
                // dictation rewrote the whole file again.
                val target = maxBytes * 9 / 10
                var total = kept.sumOf { sizeOf(it) }
                var drop = 0
                while (total > target && drop < kept.size) {
                    total -= sizeOf(kept[drop])
                    drop++
                }
                kept = kept.drop(drop)
            }
            return kept
        }

        /**
         * The `.corrupt` sidecar holds lines that could not be read; they can
         * contain transcript text, so they follow the same age limit as the
         * history and may not grow past [MAX_RECOVERY_BYTES].
         */
        private fun pruneRecoveryData(
            now: Long,
            maxDays: Int,
        ) {
            val sidecar = File(file.parentFile, file.name + CORRUPT_SUFFIX)
            if (!sidecar.isFile) return
            val tooOld = maxDays > 0 && sidecar.lastModified() < now - maxDays * 24L * 3600_000L
            if (tooOld || sidecar.length() > MAX_RECOVERY_BYTES) runCatching { sidecar.delete() }
        }

        private fun lastCompactedAt(): Long = prefs?.getLong(KEY_COMPACTED_AT, 0L) ?: 0L

        // Bytes on disk (UTF-8), to compare with the file length and the cap;
        // counting characters undercounted every non-ASCII transcript.
        private fun sizeOf(e: HistoryEntry): Long = codec.diskBytes(toJson(e).toString().toByteArray(Charsets.UTF_8).size)

        private fun isLegacyArray(): Boolean {
            if (!file.isFile || file.length() == 0L) return false
            // Unreadable: assume the current format; the read that follows
            // fails on its own and is reported as such, not as empty.
            return runCatching {
                file.bufferedReader().use { r ->
                    var c = r.read()
                    while (c != -1 && Character.isWhitespace(c)) c = r.read()
                    c == '['.code
                }
            }.getOrDefault(false)
        }

        private fun appendLine(entry: HistoryEntry): Boolean =
            try {
                // A write cut off by a crash leaves a last line without its
                // newline; start on a fresh line so only that line is damaged.
                // If that byte cannot be read, add the break anyway: a blank
                // line is skipped by every reader.
                val needsBreak =
                    file.length() > 0 &&
                        runCatching {
                            java.io.RandomAccessFile(file, "r").use { f ->
                                f.seek(f.length() - 1)
                                f.read() != '\n'.code
                            }
                        }.getOrDefault(true)
                FileOutputStream(file, true).bufferedWriter().use {
                    if (needsBreak) it.write("\n")
                    it.write(codec.encode(toJson(entry).toString()) + "\n")
                }
                true
            } catch (_: Exception) {
                false
            }

        /**
         * Every entry, oldest first; null when the file could not be read (an
         * I/O error), which callers must not mistake for an empty history.
         */
        private fun readOldestFirst(): List<HistoryEntry>? {
            if (!file.exists() || file.length() == 0L) return emptyList()
            if (isLegacyArray()) {
                // The pre-JSON-Lines format: one array. Converted on the next write.
                val text =
                    try {
                        file.readText()
                    } catch (_: java.io.IOException) {
                        return null
                    }
                return try {
                    val arr = JSONArray(text)
                    (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }.sortedBy { it.ts }
                } catch (_: Exception) {
                    // Unparseable as a whole: move it aside rather than let the
                    // next write replace every dictation with nothing.
                    runCatching { file.renameTo(File(file.parentFile, file.name + CORRUPT_SUFFIX)) }
                    emptyList()
                }
            }
            // Line by line: the file can be tens of MB, and holding it as one
            // String next to the parsed entries doubled the memory a load
            // needed.
            val good = ArrayList<HistoryEntry>()
            val bad = ArrayList<String>()
            val sealedUnreadable = ArrayList<String>()
            var sealedOpened = 0
            try {
                file.bufferedReader().useLines { lines ->
                    lines.filter { it.isNotBlank() }.forEach { line ->
                        val json = codec.decode(line)
                        if (json == null) {
                            sealedUnreadable += line
                        } else {
                            runCatching { good += fromJson(JSONObject(json)) }
                                .onSuccess { if (HistoryCodec.isSealed(line)) sealedOpened++ }
                                .onFailure { bad += line }
                        }
                    }
                }
            } catch (_: Exception) {
                return null
            }
            if (sealedUnreadable.isNotEmpty()) {
                // Sealed lines that do not open are not "corrupt" while nothing
                // sealed opens at all: that is a missing or different key, and
                // moving or rewriting them would destroy history that a key
                // could still read. Report an unreadable file and touch nothing.
                // Among lines that do open, a failing one is a damaged line
                // (a write cut off by a crash, or a changed byte) and is
                // handled like any other.
                if (sealedOpened == 0) return null
                bad += sealedUnreadable
            }
            if (bad.isNotEmpty() && codec.writable) {
                // Keep what could not be read, then drop it from the main file.
                runCatching {
                    File(file.parentFile, file.name + CORRUPT_SUFFIX).appendText(bad.joinToString("\n", postfix = "\n"))
                }
                rewrite(good)
            }
            good.sortBy { it.ts }
            return good
        }

        /** Whole-file rewrite via a temp file, oldest first. True on success. */
        private fun rewrite(entries: List<HistoryEntry>): Boolean {
            if (!codec.writable) return false
            val tmp = File(file.parentFile, file.name + TEMP_SUFFIX)
            return try {
                tmp.bufferedWriter().use { w ->
                    entries.sortedBy { it.ts }.forEach { w.write(codec.encode(toJson(it).toString())); w.write("\n") }
                }
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
                true
            } catch (_: Exception) {
                tmp.delete()
                false
            }
        }
    }

    /** Entries for a cloud backup, in the same JSON shape as the history file. */
    internal fun toBackupJson(entries: List<HistoryEntry>): JSONArray = JSONArray().apply { entries.forEach { put(toJson(it)) } }

    internal fun fromBackupJson(arr: JSONArray): List<HistoryEntry> =
        (0 until arr.length()).mapNotNull { i -> runCatching { fromJson(arr.getJSONObject(i)) }.getOrNull() }

    /**
     * Adds restored entries that are not on the phone yet (same timestamp =
     * same dictation), without their audio, then applies retention. Returns
     * how many were added, or null when history is off, could only be
     * written unencrypted without the user's yes, or the file could not be
     * read or written.
     */
    fun mergeRestored(
        ctx: Context,
        entries: List<HistoryEntry>,
    ): Int? {
        val prefs = AppPrefs.of(ctx)
        if (!enabled(prefs) || LocalData.plainRefused(ctx)) return null
        synchronized(this) {
            return try {
                store(ctx, prefs).merge(entries.map { it.copy(recording = "", durMs = 0, audioUntil = 0) })
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun toJson(e: HistoryEntry): JSONObject =
        JSONObject().apply {
            put("ts", e.ts)
            put("text", e.text)
            put("provider", e.provider)
            if (e.lang?.isNotBlank() == true) put("lang", e.lang)
            if (e.model.isNotBlank()) put("model", e.model)
            if (e.fallbackDepth > 0) put("backup", e.fallbackDepth)
            if (e.cleaned) put("cleaned", true)
            if (e.cleanupProvider.isNotBlank()) put("cleanup_provider", e.cleanupProvider)
            if (e.cleanupModel.isNotBlank()) put("cleanup_model", e.cleanupModel)
            if (e.reasoning.isNotBlank()) put("reasoning", e.reasoning)
            if (e.sttMs > 0) put("stt_ms", e.sttMs)
            if (e.cleanupMs > 0) put("cleanup_ms", e.cleanupMs)
            if (e.rawText.isNotBlank()) put("raw_text", e.rawText)
            if (e.failure.isNotBlank()) put("failure", e.failure)
            if (e.recording.isNotBlank()) put("recording", e.recording)
            if (e.durMs > 0) put("dur_ms", e.durMs)
            if (e.audioUntil > 0) put("audio_until", e.audioUntil)
        }

    private fun fromJson(o: JSONObject): HistoryEntry =
        HistoryEntry(
            ts = o.optLong("ts", 0L),
            text = o.optString("text", ""),
            provider = o.optString("provider", ""),
            lang = o.optString("lang", "").takeIf { it.isNotBlank() },
            model = o.optString("model", ""),
            fallbackDepth = o.optInt("backup", 0),
            cleaned = o.optBoolean("cleaned", false),
            cleanupProvider = o.optString("cleanup_provider", ""),
            cleanupModel = o.optString("cleanup_model", ""),
            reasoning = o.optString("reasoning", ""),
            sttMs = o.optLong("stt_ms", 0L),
            cleanupMs = o.optLong("cleanup_ms", 0L),
            rawText = o.optString("raw_text", ""),
            failure = o.optString("failure", ""),
            recording = o.optString("recording", ""),
            durMs = o.optInt("dur_ms", 0),
            audioUntil = o.optLong("audio_until", 0L),
        )
}

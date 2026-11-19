package com.julianrottenberg.verbatide

import android.content.Context
import android.util.Log
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * In-app diagnostics: a bounded ring buffer of timestamped lines that the
 * accessibility service writes to and the Settings screen can show and copy.
 *
 * Why not just logcat: dictation happens while the phone is in another app, so
 * by the time something fails the user has no adb attached. A 400-line buffer
 * plus a 256 kB on-disk mirror is enough to answer "why did that fail", and it
 * costs a few hundred kB at most.
 *
 * The buffer is synchronized on the object (the accessibility service appends
 * from its worker threads while an activity reads); the file is written on one
 * background thread, in order.
 */
object LogStore {
    private const val TAG = "LogStore"
    private const val MAX_LINES = 400
    private const val MAX_FILE_BYTES = 256L * 1024L
    private const val FILE_NAME = "verbatide.log"

    private val buffer = ArrayList<String>(MAX_LINES + 1)
    private var sinceTrim = 0

    // File I/O (an append, and past 256 kB a rewrite of the newest half) runs
    // on this one thread, in order, never on the caller's: the main thread
    // logs too, and must not wait on flash.
    private val writer =
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "verbatide-log").apply { isDaemon = true } }

    private fun writeLater(task: () -> Unit) {
        runCatching { writer.execute(task) }
    }

    // DateTimeFormatter is immutable; the SimpleDateFormat this replaced throws
    // or emits garbage when the service's worker threads format at the same time
    // (its internal Calendar is shared mutable state).
    private val stamp = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(ZoneId.systemDefault())

    fun file(ctx: Context): File = File(ctx.filesDir, FILE_NAME)

    /** "14:03:09 tag: message". Separated from [add] because [add] needs a Context. */
    internal fun formatLine(
        tag: String,
        msg: String,
        at: Instant = Instant.now(),
    ): String = "${stamp.format(at)} $tag: $msg"

    /** Appends one line to the in-memory buffer, logcat and the on-disk mirror. */
    fun add(
        tag: String,
        msg: String,
    ) {
        val line = formatLine(tag, msg)
        Log.i(tag, msg)
        synchronized(this) {
            buffer.add(line)
            while (buffer.size > MAX_LINES) buffer.removeAt(0)
            val file = pendingFile
            if (file == null) {
                // No Context yet: keep the line so attach() can flush it.
                pendingLines.add(line)
            } else if (++sinceTrim >= 25) {
                // Batched on purpose (one append per 25 lines to spare flash), but
                // the flush must carry the whole batch — writing only the current
                // line left the file with 4% of the trace and grew pendingLines
                // forever in a service that never restarts.
                sinceTrim = 0
                val batch = (pendingLines.toList() + line).joinToString("\n")
                pendingLines.clear()
                writeLater { appendToFile(file, batch) }
            } else {
                pendingLines.add(line)
            }
        }
    }

    // The on-disk mirror needs a path, which only a Context can give us. The
    // service registers it once on start; before that, lines stay in memory.
    @Volatile
    private var pendingFile: File? = null
    private val pendingLines = ArrayList<String>()

    fun attach(ctx: Context) {
        val f = file(ctx)
        synchronized(this) {
            pendingFile = f
            if (pendingLines.isNotEmpty()) {
                val queued = pendingLines.joinToString("\n")
                pendingLines.clear()
                writeLater { appendToFile(f, queued) }
            }
            installCrashFlush()
        }
    }

    /**
     * Writes the batched lines (service shutdown, or a crash about to end the
     * process). [wait] blocks until they are on disk, at most a second: a
     * crashing process gets no second chance.
     */
    fun flush(wait: Boolean = false) {
        val task =
            synchronized(this) {
                val file = pendingFile ?: return
                if (pendingLines.isEmpty()) return
                val batch = pendingLines.joinToString("\n")
                pendingLines.clear()
                sinceTrim = 0
                Runnable { appendToFile(file, batch) }
            }
        if (wait) {
            runCatching { writer.submit(task).get(1, java.util.concurrent.TimeUnit.SECONDS) }
        } else {
            writeLater { task.run() }
        }
    }

    @Volatile private var crashFlushInstalled = false

    /**
     * A crash would otherwise take the last unwritten batch (up to 24 lines,
     * the ones that explain it) with it. Flush, then hand the exception to
     * whatever handler was there before.
     */
    private fun installCrashFlush() {
        if (crashFlushInstalled) return
        crashFlushInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { flush(wait = true) }
            previous?.uncaughtException(t, e)
        }
    }

    private fun appendToFile(
        f: File,
        line: String,
    ) {
        try {
            if (f.exists() && f.length() > MAX_FILE_BYTES) {
                // Keep the newest half rather than rotating numbered files: the
                // user only ever wants the tail when something just failed.
                val keep = runCatching { f.readLines().takeLast(MAX_LINES / 2) }.getOrDefault(emptyList())
                f.writeText(keep.joinToString("\n", postfix = "\n"))
            }
            f.appendText(line + "\n")
        } catch (e: Exception) {
            Log.w(TAG, "could not write log file: ${e.message}")
        }
    }

    /** Newest last. Falls back to the on-disk mirror when the process restarted. */
    fun lines(ctx: Context): List<String> =
        synchronized(this) {
            if (buffer.isNotEmpty()) return@synchronized buffer.toList()
            val f = file(ctx)
            if (!f.exists()) return@synchronized emptyList()
            runCatching { f.readLines().takeLast(MAX_LINES) }.getOrDefault(emptyList())
        }

    fun text(ctx: Context): String = lines(ctx).joinToString("\n")

    fun clear(ctx: Context) {
        synchronized(this) {
            buffer.clear()
            pendingLines.clear()
        }
        // After any append still queued, or the file would come back.
        val f = file(ctx)
        runCatching { writer.submit { f.delete() }.get(2, java.util.concurrent.TimeUnit.SECONDS) }
    }
}


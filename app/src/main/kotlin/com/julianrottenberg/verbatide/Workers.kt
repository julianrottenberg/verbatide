package com.julianrottenberg.verbatide

import java.util.concurrent.Executors

/**
 * The one way the service side starts blocking background work (model loads,
 * history and recording files, network fallbacks, redo). The main thread
 * stays with Handler, screens use coroutines; everything else comes here
 * instead of a new raw thread per task. A cached pool reuses idle threads, and
 * each task runs under its own thread name so logs and stack dumps still say
 * what it is ("verbatide-model", "verbatide-history", ...).
 *
 * The recorder's capture loop is the exception: it owns a dedicated thread
 * that stop() joins (see [AudioCapture]).
 */
object Workers {
    private val pool =
        Executors.newCachedThreadPool { r ->
            Thread(r, "verbatide-worker").apply { isDaemon = true }
        }

    fun run(
        name: String,
        task: () -> Unit,
    ) {
        pool.execute {
            val thread = Thread.currentThread()
            val previous = thread.name
            thread.name = name
            try {
                task()
            } finally {
                thread.name = previous
            }
        }
    }
}

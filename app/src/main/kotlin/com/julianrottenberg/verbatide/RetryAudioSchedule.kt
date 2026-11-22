package com.julianrottenberg.verbatide

/**
 * Deletes a failed dictation's audio, kept only for a retry, when its day is
 * up ([HistoryManager.expireRetryAudio]), so it goes on time even when nobody
 * opens History. The accessibility service owns one and calls [update] when
 * it starts and whenever the due time changes.
 *
 * [due] is the next due time (0: none), [expire] does the deleting; it runs
 * on a worker thread, then the timer is set for whatever audio is left.
 */
class RetryAudioSchedule(
    private val threads: DictationThreads,
    private val due: () -> Long,
    private val now: () -> Long,
    private val expire: () -> Unit,
) {
    /** Main thread only. */
    private var pending: Cancellable? = null

    /** Main thread. Sets the timer for the next due audio, replacing the one set before. */
    fun update() {
        stop()
        val at = due()
        if (at == 0L) return
        pending =
            threads.postDelayed((at - now()).coerceAtLeast(0L) + SLACK_MS) {
                pending = null
                threads.background("verbatide-history") {
                    expire()
                    threads.post { update() }
                }
            }
    }

    /** Main thread. */
    fun stop() {
        pending?.cancel()
        pending = null
    }

    companion object {
        /** Past the due time, so the check never runs a moment early and finds nothing to do. */
        const val SLACK_MS = 60_000L
    }
}

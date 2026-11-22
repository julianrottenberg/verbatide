package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The service's timer for audio kept only for a retry: it fires when the next
 * one is due, so the audio goes after its day even if History is never opened.
 */
class RetryAudioScheduleTest {
    private class Timers : DictationThreads {
        class Pending(
            val delayMs: Long,
            val task: () -> Unit,
        ) {
            var cancelled = false
        }

        val pending = mutableListOf<Pending>()

        val live get() = pending.filterNot { it.cancelled }

        override fun background(
            name: String,
            task: () -> Unit,
        ) = task()

        override fun post(task: () -> Unit) = task()

        override fun postDelayed(
            delayMs: Long,
            task: () -> Unit,
        ): Cancellable {
            lateinit var p: Pending
            // A timer that ran is gone, as with a Handler.
            p = Pending(delayMs) {
                pending.remove(p)
                task()
            }
            pending += p
            return Cancellable { p.cancelled = true }
        }
    }

    private val timers = Timers()
    private var due = 0L
    private var now = 1_000_000L
    private var expired = 0

    private val schedule =
        RetryAudioSchedule(timers, due = { due }, now = { now }) {
            expired++
            due = 0L
        }

    @Test fun `nothing is scheduled while no audio is kept for a retry`() {
        schedule.update()

        assertTrue(timers.live.isEmpty())
    }

    @Test fun `the timer fires when the next audio is due`() {
        due = now + 3600_000L

        schedule.update()

        assertEquals(3600_000L + RetryAudioSchedule.SLACK_MS, timers.live.single().delayMs)
        timers.live.single().task()
        assertEquals(1, expired)
    }

    @Test fun `audio already past its time is deleted straight away`() {
        due = now - 5_000L

        schedule.update()

        assertEquals(RetryAudioSchedule.SLACK_MS, timers.live.single().delayMs)
    }

    @Test fun `a new due time replaces the timer instead of adding one`() {
        due = now + 3600_000L
        schedule.update()
        due = now + 600_000L

        schedule.update()

        assertEquals(600_000L + RetryAudioSchedule.SLACK_MS, timers.live.single().delayMs)
    }

    @Test fun `after deleting, the timer is set for the audio still kept`() {
        val later = now + 7200_000L
        due = now + 3600_000L
        val schedule =
            RetryAudioSchedule(timers, due = { due }, now = { now }) {
                expired++
                due = later
            }
        schedule.update()

        now += 3600_000L
        timers.live.single().task()

        assertEquals(3600_000L + RetryAudioSchedule.SLACK_MS, timers.live.single().delayMs)
    }

    @Test fun `stop cancels the timer`() {
        due = now + 3600_000L
        schedule.update()

        schedule.stop()

        assertTrue(timers.live.isEmpty())
    }
}

package com.julianrottenberg.verbatide

import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The accessibility service formats log lines from several worker threads at
 * once. A shared SimpleDateFormat corrupts its internal Calendar there, so the
 * formatter has to be immutable and every produced timestamp has to stay
 * parseable.
 */
class DiagnosticsTest {
    @Test
    fun `concurrent writers all produce a parseable timestamp`() {
        val threads = 8
        val perThread = 200
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val broken = AtomicInteger()
        val stampPattern = Regex("""\d{2}:\d{2}:\d{2}""")

        repeat(threads) { t ->
            pool.submit {
                start.await()
                repeat(perThread) { i ->
                    val line =
                        try {
                            LogStore.formatLine("worker", "line $t-$i", Instant.ofEpochMilli(1_700_000_000_000L + t * 1000L + i))
                        } catch (_: Exception) {
                            broken.incrementAndGet()
                            return@repeat
                        }
                    val head = line.substringBefore(' ')
                    if (!stampPattern.matches(head)) broken.incrementAndGet()
                }
                done.countDown()
            }
        }
        start.countDown()
        assertTrue("workers did not finish", done.await(30, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertTrue("malformed timestamps: ${broken.get()}", broken.get() == 0)
    }
}

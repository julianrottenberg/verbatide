package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The fal queue had two ways to leave the caller hanging or to kill the wrong
 * request: one global cancel flag, and a completed job whose result fetch failed
 * simply never called back. Both are pinned here through the injectable API.
 */
class FalTranscriberTest {
    private val wav = WavAudio.fromWav(ByteArray(1024))

    private fun scripted(
        uploadFn: (FalTranscriber.FalJob) -> String? = { "https://files/a.wav" },
        statusFn: () -> HttpReply = { HttpReply(200, """{"status":"completed"}""") },
        resultFn: () -> HttpReply = { HttpReply(200, """{"text":"hello"}""") },
    ) = object : FalApi {
        override fun upload(
            apiKey: String,
            audio: WavAudio,
            job: FalTranscriber.FalJob,
        ) = uploadFn(job)

        override fun postJson(
            url: String,
            apiKey: String,
            json: String,
            job: FalTranscriber.FalJob,
        ) = HttpReply(
            200,
            """{"request_id":"r1","status_url":"https://queue.test/r1/status","response_url":"https://queue.test/r1"}""",
        )

        override fun get(
            url: String,
            apiKey: String,
            job: FalTranscriber.FalJob,
        ) = if (url.endsWith("/status")) statusFn() else resultFn()

        override fun sleep(millis: Long) = Unit
    }

    private class Collect {
        val calls = AtomicInteger()
        val latch = CountDownLatch(1)
        @Volatile var last: FalTranscriber.Result? = null

        val callback: (FalTranscriber.Result) -> Unit = { r ->
            calls.incrementAndGet()
            last = r
            latch.countDown()
        }

        fun await(): FalTranscriber.Result {
            assertTrue("callback never fired", latch.await(20, TimeUnit.SECONDS))
            // Give a duplicate callback a chance to show up before asserting.
            Thread.sleep(50)
            return last!!
        }
    }

    @Test
    fun `completed job returns text and calls back once`() {
        val out = Collect()
        FalTranscriber.start(scripted(), wav, "key", "en", out.callback)
        val r = out.await()
        assertEquals("hello", r.text)
        assertNull(r.error)
        assertEquals("en", r.language)
        assertEquals(1, out.calls.get())
    }

    @Test
    fun `completed job whose result fetch fails still calls back`() {
        val out = Collect()
        FalTranscriber.start(
            scripted(statusFn = { HttpReply(200, """{"status":"completed"}""") }, resultFn = { HttpReply(500, "boom") }),
            wav,
            "key",
            null,
            out.callback,
        )
        val r = out.await()
        assertNull(r.text)
        assertNotNull(r.error)
        assertTrue(r.error!!, r.error.contains("could not fetch"))
        assertEquals(1, out.calls.get())
    }

    @Test
    fun `result fetch throwing still calls back`() {
        val out = Collect()
        FalTranscriber.start(
            scripted(resultFn = { throw java.io.IOException("socket closed") }),
            wav,
            "key",
            null,
            out.callback,
        )
        val r = out.await()
        assertNull(r.text)
        assertTrue(r.error!!, r.error.contains("socket closed"))
        assertEquals(1, out.calls.get())
    }

    @Test
    fun `cancel only affects its own call and a new call does not revive it`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow =
            scripted(uploadFn = { job ->
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
                if (job.isCancelled) null else "https://files/a.wav"
            })

        val first = Collect()
        val job = FalTranscriber.start(slow, wav, "key", null, first.callback)
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        job.cancel()
        assertTrue(job.isCancelled)

        // A second transcription starts while the first is still unwinding; the
        // old global flag reset would have revived the cancelled run here.
        val second = Collect()
        val job2 = FalTranscriber.start(scripted(), wav, "key", null, second.callback)
        val r2 = second.await()
        assertEquals("hello", r2.text)
        assertTrue(job.isCancelled)

        release.countDown()
        val r1 = first.await()
        assertEquals("Cancelled", r1.error)
        assertNull(r1.text)
        assertEquals(1, first.calls.get())
        assertTrue(!job2.isCancelled)
    }

    @Test
    fun `global cancel still aborts in-flight calls`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow =
            scripted(uploadFn = { job ->
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
                if (job.isCancelled) null else "https://files/a.wav"
            })
        val out = Collect()
        FalTranscriber.start(slow, wav, "key", null, out.callback)
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        FalTranscriber.cancel()
        release.countDown()
        assertEquals("Cancelled", out.await().error)
        assertEquals(1, out.calls.get())
    }

    @Test fun `only https queue urls on fal's host are trusted with the key`() {
        val ok = "https://queue.fal.run/fal-ai/wizper/requests/abc-123/status"
        org.junit.Assert.assertEquals(ok, FalTranscriber.trustedQueueUrl(ok))
        for (bad in listOf(
            "http://queue.fal.run/fal-ai/wizper/requests/abc/status",
            "https://evil.example/fal-ai/wizper/requests/abc/status",
            "https://queue.fal.run.evil.example/x",
            "https://user:pw@queue.fal.run/x",
            "https://queue.fal.run:8443/x",
            "",
        )) {
            org.junit.Assert.assertNull(bad, FalTranscriber.trustedQueueUrl(bad))
        }
    }

    @org.junit.Test fun `storage URLs must be https without credentials`() {
        val signed = "https://v3.fal.media/files/upload/abc?X-Amz-Signature=x%2By"
        org.junit.Assert.assertEquals(signed, FalTranscriber.httpsUrl(signed))
        org.junit.Assert.assertNull(FalTranscriber.httpsUrl("http://v3.fal.media/files/upload/abc"))
        org.junit.Assert.assertNull(FalTranscriber.httpsUrl("https://user:pw@v3.fal.media/x"))
        org.junit.Assert.assertNull(FalTranscriber.httpsUrl(""))
    }
}

package com.julianrottenberg.verbatide

import com.julianrottenberg.verbatide.FallbackPolicy.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class FallbackPolicyTest {
    private fun step(
        text: String?,
        error: String?,
        index: Int = 0,
        size: Int = 2,
    ) = FallbackPolicy.afterAttempt(text, error, index, size)

    @Test fun `a transcript is accepted`() = assertEquals(Step.Accept, step("hello", null))

    @Test fun `an empty answer moves on without parking`() =
        assertEquals(Step.TryNext(parkThisProvider = false, reason = "empty result"), step("", null))

    @Test fun `an empty answer from the last provider fails without parking`() =
        assertEquals(Step.Fail(false), step(null, null, index = 1))

    @Test fun `quota exhaustion parks and moves on`() =
        assertEquals(Step.TryNext(true, "quota"), step(null, "HTTP 402: payment required"))

    @Test fun `a rejected key parks and moves on`() =
        assertEquals(Step.TryNext(true, "auth"), step(null, "HTTP 401: invalid api key"))

    @Test fun `quota on the last provider still parks it`() =
        assertEquals(Step.Fail(true), step(null, "HTTP 402", index = 1))

    @Test fun `network errors move on without parking`() =
        assertEquals(Step.TryNext(false, "error"), step(null, "timeout after 45s"))

    @Test fun `a server error or rate limit moves on without parking`() {
        assertEquals(Step.TryNext(false, "error"), step(null, "HTTP 503"))
        assertEquals(Step.TryNext(false, "error"), step(null, "HTTP 429"))
    }

    @Test fun `network errors on the last provider fail without parking`() =
        assertEquals(Step.Fail(false), step(null, "timeout after 45s", index = 1))

    @Test fun `an error with text is still an error`() =
        assertEquals(Step.TryNext(true, "auth"), step("partial", "HTTP 403"))
}

package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SafeErrorTest {
    @Test fun `status codes keep only a fixed description`() {
        assertEquals("HTTP 401 (key rejected)", SafeError.summary("HTTP 401: Invalid API key sk-abc"))
        assertEquals("HTTP 402 (out of quota)", SafeError.summary("HTTP 402: insufficient balance"))
        assertEquals("HTTP 429 (rate limited)", SafeError.summary("HTTP 429"))
        assertEquals("HTTP 503 (provider error)", SafeError.summary("HTTP 503: upstream"))
    }

    @Test fun `an echoed transcript never survives`() {
        val echoed = "HTTP 400: could not process 'meet me at the clinic at 3, my PIN is 4711'"
        val s = SafeError.summary(echoed)
        assertFalse(s, s.contains("clinic"))
        assertFalse(s, s.contains("4711"))
    }

    @Test fun `transport failures map to a word`() {
        assertEquals("timeout", SafeError.summary("timeout after 45s"))
        assertEquals("no network", SafeError.summary("Unable to resolve host \"api.groq.com\""))
        assertEquals("empty result", SafeError.summary(null))
        assertEquals("error", SafeError.summary("something the provider said about your text"))
    }
}

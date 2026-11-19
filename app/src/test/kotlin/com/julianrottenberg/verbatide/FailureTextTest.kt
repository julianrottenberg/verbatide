package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Test

class FailureTextTest {
    private fun d(note: String) = FailureText.describe(note, NameStrings)

    @Test fun `every note the app stores maps to a string resource`() {
        assertEquals("failure_http(401,failure_http_key)", d(SafeError.summary("HTTP 401: Invalid API key")))
        assertEquals("failure_http(503,failure_http_provider)", d(SafeError.summary("HTTP 503: upstream")))
        assertEquals("failure_timeout", d(SafeError.summary("timeout after 45s")))
        assertEquals("failure_no_network", d(SafeError.summary("Unable to resolve host \"api.groq.com\"")))
        assertEquals("failure_cleanup_failed(failure_http(429,failure_http_rate))", d("cleanup failed: ${SafeError.summary("HTTP 429")}"))
        assertEquals("failure_guard_kept_words(34)", d("cleanup changed 34% of words; kept your words"))
        assertEquals("failure_too_long", d("too long to clean up"))
        assertEquals("failure_no_cleanup_key", d("cleanup key missing"))
        assertEquals("failure_model_unloaded", d("on-device model unloaded"))
        assertEquals("failure_local_error(IllegalStateException)", d("on-device error: IllegalStateException"))
    }

    @Test fun `an unknown note is shown as stored`() {
        assertEquals("something new", d("something new"))
        assertEquals("", d(""))
    }
}

package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Key shapes a provider error can echo, without the key ever having passed through SecurePrefs. */
class RedactTest {
    private fun assertGone(
        secret: String,
        message: String,
    ) {
        val out = SecurePrefs.redact(message)
        assertFalse("$secret survived in: $out", out.contains(secret))
    }

    @Test fun `prefixed provider keys`() {
        assertGone("sk-proj-abcdefghij123456", "401 bad key sk-proj-abcdefghij123456")
        assertGone("gsk_abcdefghij123456", "invalid gsk_abcdefghij123456")
        assertGone("tgp_v1_abcdefghij123456", "Together says tgp_v1_abcdefghij123456 is wrong")
    }

    @Test fun `fal key id and secret`() {
        val fal = "1b4e28ba-2fa1-11d2-883f-0016d3cca427:0123456789abcdef0123456789abcdef"
        assertGone(fal, "Key $fal is not valid")
    }

    @Test fun `bare random keys labelled as credentials`() {
        assertGone("Abc123Def456Ghi789Jkl012", "{\"error\":\"invalid api_key: Abc123Def456Ghi789Jkl012\"}")
        assertGone("Abc123Def456Ghi789Jkl012", "Authorization: Bearer Abc123Def456Ghi789Jkl012")
        assertGone("Abc123Def456Ghi789Jkl012", "x-api-key=Abc123Def456Ghi789Jkl012")
    }

    @Test fun `ordinary error text is left alone`() {
        val msg = "HTTP 503: upstream connect error, retry in 30 seconds"
        assertEquals(msg, SecurePrefs.redact(msg))
        // A short word after "token" is not a credential.
        assertEquals("token limit exceeded", SecurePrefs.redact("token limit exceeded"))
    }
}

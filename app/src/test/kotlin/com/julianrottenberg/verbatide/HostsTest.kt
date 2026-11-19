package com.julianrottenberg.verbatide

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostsTest {
    @Test fun `provider hosts and their subdomains match`() {
        assertTrue(Hosts.isMiniMax("https://api.minimax.io/v1/chat/completions"))
        assertTrue(Hosts.isTogether("https://api.together.xyz/v1/audio/transcriptions"))
        assertTrue(Hosts.isOpenAi("https://api.openai.com/v1/audio/transcriptions"))
        assertTrue(Hosts.isMistral("https://api.mistral.ai/v1/chat/completions"))
    }

    @Test fun `a custom endpoint that only mentions a provider in its path or host label is not that provider`() {
        assertFalse(Hosts.isMiniMax("https://proxy.example.com/minimax/v1/chat/completions"))
        assertFalse(Hosts.isTogether("https://together.ai.example.com/v1/audio/transcriptions"))
        assertFalse(Hosts.isOpenAi("https://my-api.openai.com.evil.example/v1"))
        assertFalse(Hosts.isMistral("http://localhost:8080/mistral.ai/v1"))
    }

    @Test fun `a malformed url matches nothing`() {
        assertFalse(Hosts.isMiniMax("not a url"))
        assertFalse(Hosts.matches("", "minimax.io"))
    }
}

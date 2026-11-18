package com.julianrottenberg.verbatide

import com.julianrottenberg.verbatide.ui.screens.SettingsLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLogicTest {
    @Test fun `mask shows only the last four characters`() {
        val masked = SettingsLogic.maskKey("sk-abcdefghijklmnopwxyz")
        assertEquals("•••• wxyz", masked)
        assertTrue(!masked.contains("sk-"))
    }

    @Test fun `short keys reveal nothing and blank is empty`() {
        assertEquals("••••", SettingsLogic.maskKey("abcd1234"))
        assertEquals("", SettingsLogic.maskKey("   "))
    }

    @Test fun `endpoint rules match the old dialogs`() {
        assertNull(SettingsLogic.validateEndpoint(""))
        assertNull(SettingsLogic.validateEndpoint("https://api.example.com/v1/audio/transcriptions"))
        assertNull(SettingsLogic.validateEndpoint("http://localhost:8080/v1"))
        assertNull(SettingsLogic.validateEndpoint("http://127.0.0.1:8080/v1"))
        assertNotNull(SettingsLogic.validateEndpoint("http://api.example.com/v1"))
        assertNotNull(SettingsLogic.validateEndpoint("ftp://example.com"))
        assertNotNull(SettingsLogic.validateEndpoint("not a url"))
    }

    @Test fun `language codes are two or three lowercase letters`() {
        assertEquals("uk", SettingsLogic.normalizeLanguageCode("  UK "))
        assertEquals("fil", SettingsLogic.normalizeLanguageCode("fil"))
        assertNull(SettingsLogic.normalizeLanguageCode("e"))
        assertNull(SettingsLogic.normalizeLanguageCode("english"))
        assertNull(SettingsLogic.normalizeLanguageCode("e1"))
    }

    @Test fun `language labels`() {
        assertEquals("German", SettingsLogic.languageLabel("de"))
        assertEquals("Custom (uk)", SettingsLogic.languageLabel("uk"))
    }

    @Test fun `host extraction`() {
        assertEquals("api.groq.com", SettingsLogic.hostOf("https://api.groq.com/openai/v1/x"))
        assertEquals("", SettingsLogic.hostOf("nonsense"))
    }

    @Test fun `log is newest first and capped on a line boundary`() {
        val lines = listOf("a1", "b2", "c3")
        assertEquals("c3\nb2\na1", SettingsLogic.newestFirst(lines))
        assertEquals("c3\nb2", SettingsLogic.newestFirst(lines, maxChars = 6))
    }

    @Test fun `benchmark text mentions missing models only when there are some`() {
        val t = SettingsLogic.benchmarkConfirmText(2, 1, 0, 0, 4.0)
        assertTrue(t.contains("2 transcription and 1 cleanup"))
        assertTrue(t.contains("4.0s"))
        assertTrue(!t.contains("not installed"))
        assertTrue(SettingsLogic.benchmarkConfirmText(0, 0, 1, 2, 1.0).contains("2 on-device model(s) are not installed"))
    }
}

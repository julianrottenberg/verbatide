package com.julianrottenberg.verbatide

import com.julianrottenberg.verbatide.ui.screens.SettingsLogic
import java.util.Locale
import org.junit.Assert.assertEquals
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
        assertEquals(SettingsLogic.EndpointProblem.HTTP_NOT_LOCALHOST, SettingsLogic.validateEndpoint("http://api.example.com/v1"))
        // Addresses the HTTP client would reject later, and credentials in the address.
        assertEquals(SettingsLogic.EndpointProblem.NOT_HTTPS, SettingsLogic.validateEndpoint("https://api.example.com:99999/v1"))
        assertEquals(SettingsLogic.EndpointProblem.NOT_HTTPS, SettingsLogic.validateEndpoint("https://[::1/v1"))
        assertEquals(SettingsLogic.EndpointProblem.CREDENTIALS_IN_ADDRESS, SettingsLogic.validateEndpoint("https://user:secret@api.example.com/v1"))
        // A query string is fine (Azure-style ?api-version=).
        assertNull(SettingsLogic.validateEndpoint("https://example.openai.azure.com/openai/deployments/w/audio/transcriptions?api-version=2024-06-01"))
        assertEquals(SettingsLogic.EndpointProblem.NOT_HTTPS, SettingsLogic.validateEndpoint("ftp://example.com"))
        assertEquals(SettingsLogic.EndpointProblem.NOT_HTTPS, SettingsLogic.validateEndpoint("not a url"))
    }

    @Test fun `language codes are two or three lowercase letters`() {
        assertEquals("uk", SettingsLogic.normalizeLanguageCode("  UK "))
        assertEquals("fil", SettingsLogic.normalizeLanguageCode("fil"))
        assertNull(SettingsLogic.normalizeLanguageCode("e"))
        assertNull(SettingsLogic.normalizeLanguageCode("english"))
        assertNull(SettingsLogic.normalizeLanguageCode("e1"))
    }

    @Test fun `language labels resolve to their resources`() {
        assertEquals(R.string.language_de, SettingsLogic.languageLabelRes("de"))
        assertEquals(R.string.language_auto, SettingsLogic.languageLabelRes("auto"))
        assertEquals(R.string.language_custom, SettingsLogic.languageLabelRes("uk"))
        // A known code and an unknown one never share a label resource.
        assertTrue(SettingsLogic.languageLabelRes("uk") != SettingsLogic.languageLabelRes("de"))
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

    @Test fun `benchmark confirmation gets one decimals with the given locale`() {
        assertEquals("4.0", SettingsLogic.secondsLabel(4.0, Locale.US))
        assertEquals("4,0", SettingsLogic.secondsLabel(4.0, Locale.GERMANY))
        // WAV header is excluded, so a one-second 16 kHz mono clip is one second.
        assertEquals(1.0, SettingsLogic.audioSeconds(32_000 + 44), 0.001)
    }
}

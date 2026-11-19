package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's guided cloud setup: when a checked key moves dictation to the cloud. */
class CloudSetupTest {
    private fun prefs() = FakePrefs().also { it.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).apply() }

    @Test fun `a working key switches dictation to that service, first in the chain`() {
        val prefs = prefs()
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.OPENAI, Provider.GROQ))
        assertTrue(ProviderConfig.useCloudAfterKeyCheck(prefs, Provider.GROQ, QuotaChecker.KeyCheck.WORKS))
        assertFalse(prefs.getBoolean(AppPrefs.KEY_USE_LOCAL, true))
        assertEquals(listOf(Provider.GROQ, Provider.OPENAI), ProviderConfig.chain(prefs, ProviderConfig.Purpose.STT))
    }

    @Test fun `a key that could not be checked still switches`() {
        for (check in listOf(QuotaChecker.KeyCheck.UNREACHABLE, QuotaChecker.KeyCheck.NOT_CHECKABLE)) {
            val prefs = prefs()
            assertTrue(ProviderConfig.useCloudAfterKeyCheck(prefs, Provider.FAL, check))
            assertEquals(Provider.FAL, ProviderConfig.primary(prefs, ProviderConfig.Purpose.STT))
        }
    }

    @Test fun `a rejected key or an empty account changes nothing`() {
        for (check in listOf(QuotaChecker.KeyCheck.REJECTED, QuotaChecker.KeyCheck.NO_CREDIT)) {
            val prefs = prefs()
            val before = ProviderConfig.chain(prefs, ProviderConfig.Purpose.STT)
            assertFalse(ProviderConfig.useCloudAfterKeyCheck(prefs, Provider.GROQ, check))
            assertTrue(prefs.getBoolean(AppPrefs.KEY_USE_LOCAL, false))
            assertEquals(before, ProviderConfig.chain(prefs, ProviderConfig.Purpose.STT))
        }
    }

    @Test fun `every service but Custom links to an https page for its API keys`() {
        for (p in Provider.entries) {
            val url = ProviderConfig.keysPage(p)
            if (p == Provider.CUSTOM) {
                assertEquals(null, url)
            } else {
                assertTrue("$p: $url", url != null && url.startsWith("https://"))
            }
        }
    }
}

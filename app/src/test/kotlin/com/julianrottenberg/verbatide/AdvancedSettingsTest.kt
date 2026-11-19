package com.julianrottenberg.verbatide

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What counts as "an advanced setting that differs from its default" (preferences only). */
class AdvancedSettingsTest {
    @Test fun `an empty install differs from nothing`() {
        assertFalse(AdvancedSettings.differsFromDefaults(FakePrefs()))
    }

    @Test fun `basic choices alone do not turn advanced on`() {
        val prefs =
            FakePrefs(
                mapOf(
                    AppPrefs.KEY_USE_LOCAL to false,
                    AppPrefs.KEY_MODEL_NAME to "sherpa-onnx-whisper-base",
                    AppPrefs.KEY_STT_LANGUAGE to "de",
                    AppPrefs.KEY_CLEANUP_ON to true,
                    AppPrefs.KEY_HAPTICS to false,
                    HistoryManager.KEY_HISTORY_MAX_DAYS to 7,
                ),
            )
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        assertFalse(AdvancedSettings.differsFromDefaults(prefs))
    }

    @Test fun `a second provider in a chain is advanced`() {
        val stt = FakePrefs()
        ProviderConfig.saveChain(stt, ProviderConfig.Purpose.STT, listOf(Provider.GROQ, Provider.MISTRAL))
        assertTrue(AdvancedSettings.differsFromDefaults(stt))
        val chat = FakePrefs()
        ProviderConfig.saveChain(chat, ProviderConfig.Purpose.CHAT, listOf(Provider.GROQ, Provider.OPENAI))
        assertTrue(AdvancedSettings.differsFromDefaults(chat))
    }

    @Test fun `the guard and reasoning are advanced, the cleanup level is basic`() {
        assertFalse(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf(CleanupLevel.KEY to CleanupLevel.POLISHED.key))))
        assertTrue(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf(CleanupLevel.KEY_GUARD to false))))
        assertTrue(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf(AppPrefs.KEY_REASONING to "low"))))
    }

    @Test fun `the default level and guard are not advanced`() {
        val prefs = FakePrefs(mapOf(CleanupLevel.KEY to CleanupLevel.DEFAULT.key, CleanupLevel.KEY_GUARD to CleanupLevel.DEF_GUARD, AppPrefs.KEY_REASONING to "off"))
        assertFalse(AdvancedSettings.differsFromDefaults(prefs))
    }

    @Test fun `a model override, the cloud fallback and the size limits are advanced`() {
        assertTrue(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf("stt_model_override_groq" to "whisper-large-v3"))))
        assertFalse(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf("stt_model_override_groq" to " "))))
        assertTrue(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK to true))))
        assertTrue(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf(HistoryManager.KEY_HISTORY_MAX_MB to 250))))
        assertTrue(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf(RecordingStore.KEY_KEEP_MAX to 100))))
    }

    @Test fun `a WebDAV address is advanced`() {
        assertTrue(AdvancedSettings.differsFromDefaults(FakePrefs(mapOf(CloudBackup.KEY_URL to "https://dav.example/backup"))))
    }
}

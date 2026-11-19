package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AdvancedSettings
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.CleanupLevel
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.SecurePrefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The first value of "Show advanced settings": hidden on a new install, shown where it would hide a configured setting. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AdvancedSettingsMigrationTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(ctx)

    @Test fun `a new install starts with advanced hidden`() {
        AdvancedSettings.migrate(ctx)
        assertTrue(prefs.contains(AdvancedSettings.KEY_SHOW))
        assertFalse(AdvancedSettings.shown(prefs))
    }

    @Test fun `an install with only basic settings starts hidden`() {
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).putString(AppPrefs.KEY_STT_LANGUAGE, "de").commit()
        AdvancedSettings.migrate(ctx)
        assertFalse(AdvancedSettings.shown(prefs))
    }

    @Test fun `an install with a fallback chain starts shown`() {
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ, Provider.MISTRAL))
        AdvancedSettings.migrate(ctx)
        assertTrue(AdvancedSettings.shown(prefs))
    }

    @Test fun `an install that turned the wording guard off starts shown`() {
        prefs.edit().putBoolean(CleanupLevel.KEY_GUARD, !CleanupLevel.DEF_GUARD).commit()
        AdvancedSettings.migrate(ctx)
        assertTrue(AdvancedSettings.shown(prefs))
    }

    @Test fun `a changed cleanup level alone keeps it hidden, the level is a basic setting`() {
        prefs.edit().putString(CleanupLevel.KEY, CleanupLevel.POLISHED.key).commit()
        AdvancedSettings.migrate(ctx)
        assertFalse(AdvancedSettings.shown(prefs))
    }

    @Test fun `a key behind the first provider starts shown`() {
        SecurePrefs.allowPlaintext(ctx)
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, false).commit()
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        assertTrue(SecurePrefs.putSttApiKey(ctx, "sk-other-provider-123456", Provider.MISTRAL))
        AdvancedSettings.migrate(ctx)
        assertTrue(AdvancedSettings.shown(prefs))
    }

    @Test fun `a decided value is never overwritten`() {
        prefs.edit().putBoolean(CleanupLevel.KEY_GUARD, false).putBoolean(AdvancedSettings.KEY_SHOW, false).commit()
        AdvancedSettings.migrate(ctx)
        assertFalse(AdvancedSettings.shown(prefs))
    }

    @Test fun `revealIfConfigured turns it on but never off`() {
        prefs.edit().putBoolean(AdvancedSettings.KEY_SHOW, false).commit()
        AdvancedSettings.revealIfConfigured(ctx)
        assertFalse(AdvancedSettings.shown(prefs))
        prefs.edit().putBoolean(CleanupLevel.KEY_GUARD, false).commit()
        AdvancedSettings.revealIfConfigured(ctx)
        assertTrue(AdvancedSettings.shown(prefs))
        prefs.edit().putBoolean(CleanupLevel.KEY_GUARD, true).commit()
        AdvancedSettings.revealIfConfigured(ctx)
        assertTrue(AdvancedSettings.shown(prefs))
    }
}

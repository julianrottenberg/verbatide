package com.julianrottenberg.verbatide

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [SecurePrefs] end to end on the real Keystore: a provider key goes in, comes
 * back out, and is not on disk in the clear. These tests use the app's real
 * stores (that is the point), so they remember what the Groq slots held and
 * put it back afterwards.
 */
@RunWith(AndroidJUnit4::class)
class SecurePrefsInstrumentedTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val provider = Provider.GROQ
    private val slots =
        listOf(
            SecurePrefs.sttKeyFor(provider),
            SecurePrefs.chatKeyFor(provider),
            SecurePrefs.KEY_STT_API_KEY,
            SecurePrefs.KEY_STT_API_KEY + "_owner",
            SecurePrefs.KEY_CHAT_API_KEY,
            SecurePrefs.KEY_CHAT_API_KEY + "_owner",
            SecurePrefs.KEY_API_KEY,
        )
    private var saved = emptyMap<String, String>()

    @Before
    fun remember() {
        assertTrue("the Keystore must work on this device", SecurePrefs.isEncrypted(ctx))
        saved = slots.associateWith { SecurePrefs.getKey(ctx, it) }
        // Start from nothing, so the assertions are about this test's key.
        slots.forEach { SecurePrefs.putKey(ctx, it, "") }
    }

    @After
    fun restore() {
        slots.forEach { SecurePrefs.putKey(ctx, it, saved[it].orEmpty()) }
    }

    private fun prefsText(name: String): String {
        val f = ctx.dataDir.resolve("shared_prefs/$name.xml")
        return if (f.exists()) f.readText() else ""
    }

    @Test
    fun providerKeyRoundTripsAndIsNotStoredInTheClear() {
        val key = "gsk_instrumented0123456789abcdef"
        assertTrue(SecurePrefs.putSttApiKey(ctx, key, provider))
        assertEquals(key, SecurePrefs.getSttApiKey(ctx, provider))
        assertTrue(SecurePrefs.hasSttApiKey(ctx, provider))
        assertFalse("the chat slot of the same provider is separate", SecurePrefs.hasChatApiKey(ctx, provider))

        for (file in listOf(AppPrefs.NAME, KeystoreStore.FILE_NAME)) {
            assertFalse("the key must not appear in $file.xml", prefsText(file).contains(key))
        }
        assertTrue("the key is in the encrypted store", prefsText(KeystoreStore.FILE_NAME).contains(SecurePrefs.sttKeyFor(provider)))
    }

    @Test
    fun anotherProviderDoesNotInheritTheKey() {
        SecurePrefs.putSttApiKey(ctx, "gsk_instrumented0123456789abcdef", provider)
        assertEquals("", SecurePrefs.getSttApiKey(ctx, Provider.OPENAI))
    }

    @Test
    fun clearingAKeyClearsIt() {
        SecurePrefs.putSttApiKey(ctx, "gsk_instrumented0123456789abcdef", provider)
        SecurePrefs.putSttApiKey(ctx, "", provider)
        assertFalse(SecurePrefs.hasSttApiKey(ctx, provider))
        assertFalse(prefsText(KeystoreStore.FILE_NAME).contains(SecurePrefs.sttKeyFor(provider)))
    }

    @Test
    fun theKeyIsRedactedFromErrorText() {
        val key = "gsk_instrumented0123456789abcdef"
        SecurePrefs.putSttApiKey(ctx, key, provider)
        SecurePrefs.getSttApiKey(ctx, provider)
        assertFalse(SecurePrefs.redact("401 for key $key").contains(key))
    }
}

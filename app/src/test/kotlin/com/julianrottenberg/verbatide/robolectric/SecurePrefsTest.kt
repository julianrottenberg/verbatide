package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.SecurePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Robolectric has no Android keystore, which is exactly the broken-keystore
 * case: keys must never land in the plain file without the user's consent.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class SecurePrefsTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun `without a keystore a key is refused and nothing is written`() {
        assertFalse(SecurePrefs.isEncrypted(ctx))
        assertFalse(SecurePrefs.putSttApiKey(ctx, "sk-test-0123456789", Provider.GROQ))
        assertEquals("", SecurePrefs.getSttApiKey(ctx, Provider.GROQ))
        assertTrue(
            "no key material in the plain file",
            SecurePrefs.plainPrefs(ctx).all.values.none { it.toString().contains("sk-test-0123456789") },
        )
    }

    @Test fun `with the user's consent the key is stored and read back`() {
        SecurePrefs.allowPlaintext(ctx)
        assertTrue(SecurePrefs.putSttApiKey(ctx, "sk-test-0123456789", Provider.GROQ))
        assertEquals("sk-test-0123456789", SecurePrefs.getSttApiKey(ctx, Provider.GROQ))
    }

    @Test fun `removing a key works without consent`() {
        SecurePrefs.allowPlaintext(ctx)
        SecurePrefs.putChatApiKey(ctx, "sk-chat-0123456789", Provider.OPENAI)
        SecurePrefs.plainPrefs(ctx).edit().remove("allow_plaintext_keys").commit()
        assertTrue(SecurePrefs.putChatApiKey(ctx, "", Provider.OPENAI))
        assertEquals("", SecurePrefs.getChatApiKey(ctx, Provider.OPENAI))
    }

    @Test fun `one provider's key is never handed to another`() {
        SecurePrefs.allowPlaintext(ctx)
        SecurePrefs.putSttApiKey(ctx, "sk-groq-0123456789", Provider.GROQ)
        assertEquals("", SecurePrefs.getSttApiKey(ctx, Provider.OPENAI))
        assertEquals("sk-groq-0123456789", SecurePrefs.getSttApiKey(ctx, Provider.GROQ))
    }

    @Test fun `a provider error echoing the key is redacted`() {
        SecurePrefs.allowPlaintext(ctx)
        SecurePrefs.putSttApiKey(ctx, "sk-groq-0123456789", Provider.GROQ)
        SecurePrefs.getSttApiKey(ctx, Provider.GROQ)
        val redacted = SecurePrefs.redact("401 invalid key sk-groq-0123456789 for this request")
        assertFalse(redacted.contains("sk-groq-0123456789"))
    }
}

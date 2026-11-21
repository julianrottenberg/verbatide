package com.julianrottenberg.verbatide

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.testing.ScratchPrefsContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import javax.crypto.KeyGenerator

/**
 * [KeystoreStore] on the real AndroidKeyStore. The JVM suite checks the
 * format with an in-memory key; what only a device can show is that the
 * Keystore key is created, never leaves the Keystore, survives a re-open,
 * and that the slot really is bound into the ciphertext.
 */
@RunWith(AndroidJUnit4::class)
class KeystoreStoreInstrumentedTest {
    private lateinit var ctx: ScratchPrefsContext

    @Before
    fun setUp() {
        ctx = ScratchPrefsContext(ApplicationProvider.getApplicationContext<Context>())
        ctx.cleanUp(KeystoreStore.FILE_NAME, KeystoreStore.LEGACY_FILE_NAME)
        // A pre-0.12 master key left on the device (the app deletes it on first
        // use; nothing can read what it protected any more) would make the
        // dropLegacy tests depend on test order. The app's own copy of the
        // legacy prefs file is never touched: ScratchPrefsContext renames it.
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.let { if (it.containsAlias(LEGACY_ALIAS)) it.deleteEntry(LEGACY_ALIAS) }
    }

    @After
    fun tearDown() {
        ctx.cleanUp(KeystoreStore.FILE_NAME, KeystoreStore.LEGACY_FILE_NAME)
    }

    @Test
    fun roundTrip() {
        val store = KeystoreStore.open(ctx)
        store.put("stt_api_key_test", "sk-roundtrip-0123456789")
        assertEquals("sk-roundtrip-0123456789", store.get("stt_api_key_test"))
        assertTrue(store.contains("stt_api_key_test"))
        assertEquals(setOf("stt_api_key_test"), store.slots())
        assertNull(store.get("stt_api_key_other"))
    }

    @Test
    fun valueIsNotStoredInThePlain() {
        val store = KeystoreStore.open(ctx)
        store.put("stt_api_key_test", "sk-plaintext-marker-0123456789")
        val xml = ctx.prefsFile(KeystoreStore.FILE_NAME).readText()
        assertTrue("the slot name is stored as it is", xml.contains("stt_api_key_test"))
        assertFalse("the value must not appear in the file", xml.contains("sk-plaintext-marker-0123456789"))
    }

    @Test
    fun sameValueEncryptsDifferentlyEachTime() {
        val store = KeystoreStore.open(ctx)
        val prefs = ctx.getSharedPreferences(KeystoreStore.FILE_NAME, Context.MODE_PRIVATE)
        store.put("a", "same-value-same-value")
        val first = prefs.getString("a", null)
        store.put("a", "same-value-same-value")
        val second = prefs.getString("a", null)
        assertNotEquals("a fresh IV per write", first, second)
    }

    @Test
    fun valueCopiedIntoAnotherSlotFailsToDecrypt() {
        val store = KeystoreStore.open(ctx)
        store.put("stt_api_key_groq", "sk-groq-0123456789abcdef")
        val prefs = ctx.getSharedPreferences(KeystoreStore.FILE_NAME, Context.MODE_PRIVATE)
        val stolen = prefs.getString("stt_api_key_groq", null)!!
        prefs.edit().putString("stt_api_key_openai", stolen).commit()
        try {
            store.get("stt_api_key_openai")
            fail("a value moved to another slot must not decrypt")
        } catch (_: KeystoreStore.Unreadable) {
            // the slot is the AAD: this is the point
        }
        // The slot it came from is unaffected.
        assertEquals("sk-groq-0123456789abcdef", store.get("stt_api_key_groq"))
    }

    @Test
    fun tamperedValueFailsToDecrypt() {
        val store = KeystoreStore.open(ctx)
        store.put("stt_api_key_groq", "sk-groq-0123456789abcdef")
        val prefs = ctx.getSharedPreferences(KeystoreStore.FILE_NAME, Context.MODE_PRIVATE)
        val bytes = java.util.Base64.getDecoder().decode(prefs.getString("stt_api_key_groq", null)!!)
        bytes[bytes.size - 1] = (bytes.last().toInt() xor 1).toByte()
        prefs.edit().putString("stt_api_key_groq", java.util.Base64.getEncoder().encodeToString(bytes)).commit()
        try {
            store.get("stt_api_key_groq")
            fail("a modified ciphertext must not decrypt")
        } catch (_: KeystoreStore.Unreadable) {
        }
    }

    @Test
    fun blankValueRemovesTheSlot() {
        val store = KeystoreStore.open(ctx)
        store.put("stt_api_key_test", "sk-blank-0123456789")
        assertTrue(store.contains("stt_api_key_test"))
        store.put("stt_api_key_test", "   ")
        assertFalse(store.contains("stt_api_key_test"))
        assertNull(store.get("stt_api_key_test"))
        assertFalse(ctx.prefsFile(KeystoreStore.FILE_NAME).readText().contains("stt_api_key_test"))
    }

    @Test
    fun valueSurvivesReopeningTheStore() {
        KeystoreStore.open(ctx).put("chat_api_key_test", "sk-reopen-0123456789")
        // A new store object finds the Keystore key by its alias and reads the
        // same file: what happens after the process restarts.
        val reopened = KeystoreStore.open(ctx)
        assertEquals("sk-reopen-0123456789", reopened.get("chat_api_key_test"))
        // And the plain prefs object is re-read from disk, not from the first store's cache.
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey("verbatide_api_keys_v1", null)
        assertEquals("AES", key.algorithm)
        assertNull("the Keystore never hands out the key material", key.encoded)
    }

    @Test
    fun dropLegacyDeletesTheFileAndTheKeystoreAlias() {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        createLegacyAlias()
        ctx
            .getSharedPreferences(KeystoreStore.LEGACY_FILE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("__androidx_security_crypto_encrypted_prefs_key_keyset__", "tink")
            .putString("stt_api_key_groq", "encrypted-by-the-old-library")
            .commit()
        assertTrue(ctx.prefsFile(KeystoreStore.LEGACY_FILE_NAME).exists())
        assertTrue(ks.containsAlias(LEGACY_ALIAS))

        assertTrue("it held a real key, so the app must say so", KeystoreStore.dropLegacy(ctx))

        assertFalse("legacy prefs file is deleted", ctx.prefsFile(KeystoreStore.LEGACY_FILE_NAME).exists())
        val after = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse("legacy master key is deleted", after.containsAlias(LEGACY_ALIAS))
    }

    @Test
    fun dropLegacyWithOnlyTinkKeysetsReportsNoLostKeys() {
        ctx
            .getSharedPreferences(KeystoreStore.LEGACY_FILE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("__androidx_security_crypto_encrypted_prefs_key_keyset__", "tink")
            .commit()
        assertFalse(KeystoreStore.dropLegacy(ctx))
        assertFalse(ctx.prefsFile(KeystoreStore.LEGACY_FILE_NAME).exists())
    }

    @Test
    fun dropLegacyWhenThereIsNothingIsHarmless() {
        assertFalse(KeystoreStore.dropLegacy(ctx))
    }

    private fun createLegacyAlias() {
        KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec
                        .Builder(LEGACY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
    }

    private companion object {
        // security-crypto's master key alias; private in KeystoreStore.
        const val LEGACY_ALIAS = "_androidx_security_master_key_"
    }
}

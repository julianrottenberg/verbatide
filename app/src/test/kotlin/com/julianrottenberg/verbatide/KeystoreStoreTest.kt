package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.KeyGenerator

/**
 * The key store's format, with a software AES key standing in for the one
 * the Android Keystore holds on a phone: the cipher and layout are the same.
 */
class KeystoreStoreTest {
    private val prefs = FakePrefs()
    private val store = KeystoreStore(prefs, KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())

    @Test fun `a key round-trips and is not stored in the clear`() {
        store.put("stt_api_key_groq", "gsk_example_secret_value")
        assertEquals("gsk_example_secret_value", store.get("stt_api_key_groq"))
        val stored = prefs.getString("stt_api_key_groq", null)!!
        assertFalse(stored.contains("gsk_example"))
        // 12-byte IV + ciphertext + 16-byte tag.
        assertEquals(12 + "gsk_example_secret_value".length + 16, Base64.getDecoder().decode(stored).size)
    }

    @Test fun `each write uses a fresh IV`() {
        store.put("a", "same value here")
        val first = prefs.getString("a", null)
        store.put("a", "same value here")
        assertNotEquals(first, prefs.getString("a", null))
    }

    @Test fun `a value copied into another slot does not decrypt there`() {
        store.put("stt_api_key_groq", "gsk_example_secret_value")
        prefs.edit().putString("chat_api_key_openai", prefs.getString("stt_api_key_groq", null)).commit()
        val thrown = runCatching { store.get("chat_api_key_openai") }.exceptionOrNull()
        assertTrue(thrown is KeystoreStore.Unreadable)
    }

    @Test fun `a tampered value does not decrypt`() {
        store.put("k", "secret value 123")
        val bytes = Base64.getDecoder().decode(prefs.getString("k", null))
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        prefs.edit().putString("k", Base64.getEncoder().encodeToString(bytes)).commit()
        assertTrue(runCatching { store.get("k") }.exceptionOrNull() is KeystoreStore.Unreadable)
    }

    @Test fun `a blank value removes the slot`() {
        store.put("k", "secret value 123")
        assertTrue(store.contains("k"))
        store.put("k", "  ")
        assertFalse(store.contains("k"))
        assertNull(store.get("k"))
    }
}

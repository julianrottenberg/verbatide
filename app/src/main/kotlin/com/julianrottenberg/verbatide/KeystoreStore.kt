package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The encrypted store for API keys: one AES-256-GCM key that the Android
 * Keystore generates and never lets out of secure hardware (or the Keystore
 * process), and a private prefs file of `slot -> base64(iv | ciphertext)`.
 *
 * It replaces androidx.security:security-crypto (EncryptedSharedPreferences),
 * which Google deprecated. The slot name is bound into every value as
 * associated data, so a value copied into another slot fails to decrypt
 * instead of becoming that slot's key. Slot names themselves are not secret
 * (`stt_api_key_groq`) and are stored as they are. One slot holds the local
 * data key that seals the history and kept recordings ([LocalData]).
 *
 * Construct through [open] in the app; the plain constructor takes any
 * [SecretKey] so the format can be tested on the JVM.
 */
// commit(), not apply(): a key the user just saved must be on disk before the
// save reports success, or a crash right after would lose it silently.
@android.annotation.SuppressLint("ApplySharedPref")
internal class KeystoreStore(
    private val prefs: SharedPreferences,
    private val key: SecretKey,
) {
    class Unreadable(
        cause: Throwable,
    ) : Exception("stored value could not be decrypted", cause) {
        /**
         * True when the value itself is the problem (it fails authentication
         * or is malformed), so a later try cannot succeed: the key it was
         * sealed under is gone. False for a Keystore that failed just now,
         * which may work again. Callers that would replace a key must check.
         */
        val permanent: Boolean
            get() =
                cause is javax.crypto.AEADBadTagException ||
                    cause is javax.crypto.BadPaddingException ||
                    cause is IllegalArgumentException ||
                    cause is IllegalStateException
    }

    fun contains(slot: String): Boolean = prefs.contains(slot)

    fun slots(): Set<String> = prefs.all.keys

    /** The value of [slot], or null when there is none. @throws Unreadable when it cannot be decrypted. */
    fun get(slot: String): String? {
        val stored = prefs.getString(slot, null) ?: return null
        return try {
            val bytes = Base64.getDecoder().decode(stored)
            require(bytes.size > IV_BYTES) { "too short" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            cipher.updateAAD(slot.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        } catch (e: Exception) {
            throw Unreadable(e)
        }
    }

    /** Stores [value] under [slot]; a blank value removes the slot. Synchronous, so a key is on disk when this returns. */
    fun put(
        slot: String,
        value: String,
    ) {
        if (value.isBlank()) {
            remove(slot)
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The Keystore picks the IV (it refuses caller-chosen ones); read it back.
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(slot.toByteArray(Charsets.UTF_8))
        val sealed = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "unexpected IV length ${iv.size}" }
        prefs.edit().putString(slot, Base64.getEncoder().encodeToString(iv + sealed)).commit()
    }

    fun remove(slot: String) {
        if (prefs.contains(slot)) prefs.edit().remove(slot).commit()
    }

    companion object {
        const val FILE_NAME = "verbatide_keys"
        private const val ALIAS = "verbatide_api_keys_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        /**
         * The store, creating its Keystore key on first use. Throws when the
         * phone's Keystore does not work; callers fall back as before
         * (plaintext only with the user's consent).
         */
        fun open(ctx: Context): KeystoreStore {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = keyStore.getKey(ALIAS, null) as? SecretKey
            val key =
                existing ?: KeyGenerator
                    .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                    .apply {
                        init(
                            KeyGenParameterSpec
                                .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                                .setKeySize(256)
                                .setRandomizedEncryptionRequired(true)
                                .build(),
                        )
                    }.generateKey()
            return KeystoreStore(ctx.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE), key)
        }

        /** Where security-crypto kept the keys before 0.12, and its master key's Keystore alias. */
        internal const val LEGACY_FILE_NAME = "phonewhisper_secure"
        private const val LEGACY_MASTER_KEY_ALIAS = "_androidx_security_master_key_"

        /**
         * Deletes the pre-0.12 encrypted key file and its master key. Its
         * values cannot be read without the deprecated library, so the keys in
         * it have to be entered again. True when there was such a file with
         * keys in it, so the app can say so once.
         */
        fun dropLegacy(ctx: Context): Boolean {
            val legacy = ctx.getSharedPreferences(LEGACY_FILE_NAME, Context.MODE_PRIVATE)
            // Tink's keysets live in the same file under "__androidx_security_crypto…"
            // names; only real entries count as keys the user loses.
            val hadKeys = runCatching { legacy.all.keys.any { !it.startsWith("__androidx_security_crypto") } }.getOrDefault(false)
            runCatching { ctx.deleteSharedPreferences(LEGACY_FILE_NAME) }
            runCatching {
                KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.let { ks ->
                    if (ks.containsAlias(LEGACY_MASTER_KEY_ALIAS)) ks.deleteEntry(LEGACY_MASTER_KEY_ALIAS)
                }
            }
            return hadKeys
        }
    }
}

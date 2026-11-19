package com.julianrottenberg.verbatide

import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password protection for backups that contain API keys.
 *
 * An export with keys used to be a plaintext JSON file wherever the user
 * saved it (Downloads, a cloud drive). Now keys can only leave the device
 * inside this envelope: PBKDF2-HMAC-SHA256 (600 000 iterations, per-file
 * random salt) derives an AES-256-GCM key; GCM authenticates the whole file,
 * so a wrong password or a tampered file fails instead of importing garbage.
 */
object BackupCrypto {
    const val FORMAT = "verbatide-encrypted-backup"
    private const val VERSION = 1
    // OWASP's current recommendation for PBKDF2-HMAC-SHA256. Each file stores
    // its own count, so exports made with the earlier 310 000 still open.
    private const val ITERATIONS = 600_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    const val MIN_PASSWORD = 8

    class WrongPassword : Exception("Wrong password or damaged file")

    private val b64e = Base64.getEncoder()
    private val b64d = Base64.getDecoder()

    fun isEncrypted(text: String): Boolean = runCatching { JSONObject(text).optString("format") == FORMAT }.getOrDefault(false)

    fun encrypt(
        plaintext: String,
        password: CharArray,
        random: SecureRandom = SecureRandom(),
        iterations: Int = ITERATIONS,
    ): String {
        require(password.size >= MIN_PASSWORD) { "Password must have at least $MIN_PASSWORD characters" }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(FORMAT.toByteArray())
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return JSONObject()
            .put("format", FORMAT)
            .put("v", VERSION)
            .put("kdf", "PBKDF2WithHmacSHA256")
            .put("iterations", iterations)
            .put("salt", b64e.encodeToString(salt))
            .put("iv", b64e.encodeToString(iv))
            .put("ciphertext", b64e.encodeToString(ct))
            .toString(2)
    }

    /** @throws WrongPassword for a wrong password or a modified file. */
    fun decrypt(
        envelope: String,
        password: CharArray,
    ): String {
        val o = JSONObject(envelope)
        require(o.optString("format") == FORMAT) { "Not an encrypted Verbatide backup" }
        require(o.optInt("v") == VERSION) { "Backup was made by a newer Verbatide" }
        val iterations = o.getInt("iterations")
        // Bound the work an attacker-supplied file can make us do.
        require(iterations in 100_000..5_000_000) { "Invalid backup parameters" }
        val salt = b64d.decode(o.getString("salt"))
        val iv = b64d.decode(o.getString("iv"))
        val ct = b64d.decode(o.getString("ciphertext"))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(FORMAT.toByteArray())
        return try {
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: AEADBadTagException) {
            throw WrongPassword()
        }
    }

    private fun key(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}

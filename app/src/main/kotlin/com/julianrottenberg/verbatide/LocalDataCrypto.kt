package com.julianrottenberg.verbatide

import android.content.Context
import java.io.File
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM under one random data key, for the history file and the kept
 * recordings.
 *
 * The data key is not the Keystore key: every Keystore operation is a binder
 * call, far too slow for paging and searching thousands of history lines. The
 * Keystore key ([KeystoreStore]) only protects the data key, which is held in
 * memory once it has been opened ([LocalData]).
 *
 * A sealed value is `iv (12 bytes) | ciphertext | tag (16 bytes)`; the
 * associated data names what the value is, so a line cannot be passed off as a
 * recording or the other way round. The plain constructor takes any
 * [SecretKey] so the format can be tested on the JVM.
 */
internal class LocalDataCrypto(
    private val key: SecretKey,
) {
    /** The value could not be opened: wrong key, wrong context, or the bytes were changed. */
    class Unreadable(
        cause: Throwable? = null,
    ) : Exception("sealed value could not be opened", cause)

    fun seal(
        plain: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        return iv + cipher.doFinal(plain)
    }

    /** @throws Unreadable when [sealed] does not open under this key and [aad]. */
    fun open(
        sealed: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        if (sealed.size < IV_BYTES + TAG_BYTES) throw Unreadable()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            cipher.updateAAD(aad)
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (e: GeneralSecurityException) {
            throw Unreadable(e)
        }
    }

    /** One history line: `v1:` + base64(iv | ciphertext | tag). */
    fun sealLine(json: String): String = LINE_PREFIX + Base64.getEncoder().encodeToString(seal(json.toByteArray(Charsets.UTF_8), HISTORY_AAD))

    /** @throws Unreadable when [line] is not a sealed line that opens under this key. */
    fun openLine(line: String): String {
        if (!isSealedLine(line)) throw Unreadable()
        val bytes =
            try {
                Base64.getDecoder().decode(line.trim().substring(LINE_PREFIX.length))
            } catch (e: IllegalArgumentException) {
                throw Unreadable(e)
            }
        return String(open(bytes, HISTORY_AAD), Charsets.UTF_8)
    }

    /**
     * Seals [id]'s recording into [out] in 64 KiB segments (see [RecordingFormat]);
     * close the returned stream to write the final segment.
     */
    fun sealingStream(
        out: OutputStream,
        id: String,
    ): OutputStream = SealingOutputStream(key, out, id)

    /** [id]'s recording in [file] for random access, or null when it does not open. */
    fun openSource(
        file: File,
        id: String,
    ): SealedRecording? = SealedRecording.open(key, file, id)

    /**
     * The whole recording [id] from [file], or null (never a partial result)
     * when it does not open. Decrypts segment by segment into one array of the
     * exact size: no ciphertext copy of the file is held.
     */
    fun openRecording(
        file: File,
        id: String,
    ): ByteArray? =
        try {
            openSource(file, id)?.use { it.readAll() }
        } catch (_: Exception) {
            null
        }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        const val LINE_PREFIX = "v1:"
        private val HISTORY_AAD = "verbatide-history-v1".toByteArray(Charsets.UTF_8)
        private val random = SecureRandom()

        /** True for a line this class wrote (whether or not it can be opened). */
        fun isSealedLine(line: String): Boolean = line.trimStart().startsWith(LINE_PREFIX)

        fun newKey(): SecretKey = SecretKeySpec(ByteArray(32).also(random::nextBytes), "AES")
    }
}

/**
 * The data key and where it comes from: one slot of the encrypted key store
 * ([KeystoreStore], opened through [SecurePrefs]), created on first use and
 * cached in memory afterwards.
 *
 * What a caller gets from [access]:
 *  - [Access.Ready]: seal and open.
 *  - [Access.Plain]: this phone has no working encrypted store (the user
 *    consented to plaintext key storage, or its Keystore is broken) and
 *    nothing on disk is encrypted. History and recordings are written
 *    plaintext only once the user agreed ([allowPlain]; Home asks); until
 *    then nothing new is written, and older plain data stays readable.
 *  - [Access.Unavailable]: the store failed just now but data on disk is
 *    encrypted. Nothing of it is read, rewritten or deleted until it works
 *    again, and nothing new is written in plain next to it.
 *
 * A key that is gone for good (the slot cannot be decrypted, or the slot is
 * missing while encrypted data exists) is handled here, once: the encrypted
 * history is set aside as `.locked`, a new key is made, and the Home screen is
 * told once. See [lockedNoticePending].
 */
internal object LocalData {
    /** The slot in [KeystoreStore]. Not an API key: never exported, never in a backup, never shown. */
    const val SLOT = "local_data_key_v1"

    /** Plain-prefs flag behind the Home notice. */
    const val KEY_LOCKED_NOTICE = "history_locked_notice"

    sealed interface Access {
        class Ready(
            val crypto: LocalDataCrypto,
        ) : Access

        data object Plain : Access

        data object Unavailable : Access
    }

    @Volatile
    private var cached: LocalDataCrypto? = null

    fun access(ctx: Context): Access {
        cached?.let { return Access.Ready(it) }
        synchronized(this) {
            cached?.let { return Access.Ready(it) }
            val app = ctx.applicationContext
            val store = SecurePrefs.storeOrNull(app)
            if (store == null) return if (hasSealedData(app)) Access.Unavailable else Access.Plain
            val key =
                try {
                    readKey(store)
                } catch (e: KeystoreStore.Unreadable) {
                    // A Keystore that failed just now is not a key that is gone.
                    if (!e.permanent) return Access.Unavailable
                    return replaceLostKey(app, store) ?: Access.Unavailable
                }
            if (key != null) return Access.Ready(LocalDataCrypto(key).also(::publish))
            if (hasSealedData(app)) return replaceLostKey(app, store) ?: Access.Unavailable
            return createKey(store)?.let { Access.Ready(LocalDataCrypto(it).also(::publish)) }
                ?: if (hasSealedData(app)) Access.Unavailable else Access.Plain
        }
    }

    /** Plain-prefs flag: the user agreed, for this phone, to keep History and recordings unencrypted. */
    private const val KEY_ALLOW_PLAIN = "allow_plain_history"

    fun plainAllowed(ctx: Context): Boolean = SecurePrefs.plainPrefs(ctx).getBoolean(KEY_ALLOW_PLAIN, false)

    fun allowPlain(ctx: Context) {
        SecurePrefs.plainPrefs(ctx).edit().putBoolean(KEY_ALLOW_PLAIN, true).apply()
    }

    /**
     * True when nothing new may be written to History or recordings: this
     * phone can only store them plain ([Access.Plain]) and the user has not
     * agreed to that. What is already on disk stays readable and deletable.
     */
    fun plainRefused(ctx: Context): Boolean = access(ctx) == Access.Plain && !plainAllowed(ctx)

    /** True once, until [dismissLockedNotice]: older history could not be read on this phone. */
    fun lockedNoticePending(ctx: Context): Boolean = SecurePrefs.plainPrefs(ctx).getBoolean(KEY_LOCKED_NOTICE, false)

    fun dismissLockedNotice(ctx: Context) {
        SecurePrefs.plainPrefs(ctx).edit().remove(KEY_LOCKED_NOTICE).apply()
    }

    private fun publish(crypto: LocalDataCrypto) {
        cached = crypto
    }

    private fun readKey(store: KeystoreStore): SecretKey? {
        val stored = store.get(SLOT) ?: return null
        val bytes =
            try {
                Base64.getDecoder().decode(stored)
            } catch (e: IllegalArgumentException) {
                throw KeystoreStore.Unreadable(e)
            }
        if (bytes.size != 32) throw KeystoreStore.Unreadable(IllegalStateException("data key has ${bytes.size} bytes"))
        SecurePrefs.registerSecret(stored)
        return SecretKeySpec(bytes, "AES")
    }

    /** A fresh key in the slot, or null when the store would not take it. */
    private fun createKey(store: KeystoreStore): SecretKey? =
        try {
            val key = LocalDataCrypto.newKey()
            val encoded = Base64.getEncoder().encodeToString(key.encoded)
            store.put(SLOT, encoded)
            SecurePrefs.registerSecret(encoded)
            key
        } catch (_: Exception) {
            null
        }

    /**
     * The old key cannot come back. Set the encrypted history aside untouched
     * (it is not deleted: only Delete all removes it), start a new key, and
     * leave a note for the Home screen. Null when no new key could be stored,
     * in which case nothing was moved.
     */
    private fun replaceLostKey(
        ctx: Context,
        store: KeystoreStore,
    ): Access? {
        val key = createKey(store) ?: return null
        val movedHistory = HistoryManager.setAside(HistoryManager.historyFile(ctx))
        if (movedHistory || RecordingStore.hasSealedFiles(ctx)) {
            SecurePrefs.plainPrefs(ctx).edit().putBoolean(KEY_LOCKED_NOTICE, true).apply()
            LogStore.add("history", "The key for stored history is gone; older history was set aside and a new key started")
        }
        return Access.Ready(LocalDataCrypto(key).also(::publish))
    }

    /** Sealed history lines or recordings on disk, judged by the first and last line and the file names. */
    private fun hasSealedData(ctx: Context): Boolean =
        HistoryManager.hasSealedLines(HistoryManager.historyFile(ctx)) || RecordingStore.hasSealedFiles(ctx)

    /** Tests: forget the cached key (and with it any state of a previous test). */
    @androidx.annotation.VisibleForTesting
    fun resetForTest() {
        cached = null
    }
}

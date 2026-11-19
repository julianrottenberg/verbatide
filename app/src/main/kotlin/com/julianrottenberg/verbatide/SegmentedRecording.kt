package com.julianrottenberg.verbatide

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The layout of a sealed recording (`<id>.wav.enc`): a STREAM-style
 * segmented AEAD (the construction age and Tink use), so neither writing nor
 * reading ever holds more than one segment of the recording besides the
 * plaintext the caller asked for. (Android's Conscrypt buffers a whole
 * AES-GCM message until `doFinal`, which is why one GCM message per file does
 * not do.)
 *
 * ```
 * "VREC" 0x02 | nonce prefix (7 random bytes) | segment | segment | … | final segment
 * ```
 *
 * Each segment is AES-256-GCM under the data key over at most 64 KiB of
 * plaintext, followed by its 16-byte tag. The 12-byte nonce is the prefix, the
 * segment counter (4 bytes, big endian) and a last flag (1 byte: 1 on the final
 * segment, else 0). The associated data is `verbatide-recording-v2:<id>` and the
 * 12 header bytes. Every segment but the last is full. A recording always ends
 * with exactly one final segment: empty only when the recording is empty,
 * otherwise 1 to 64 KiB. That makes a dropped or cut final segment, a dropped
 * or reordered middle segment, a segment moved from another file or id, and a
 * changed byte all fail to authenticate.
 */
internal object RecordingFormat {
    val MAGIC = byteArrayOf('V'.code.toByte(), 'R'.code.toByte(), 'E'.code.toByte(), 'C'.code.toByte(), 2)
    const val PREFIX_BYTES = 7
    val HEADER_BYTES = MAGIC.size + PREFIX_BYTES
    const val SEGMENT = 64 * 1024
    const val TAG_BYTES = 16
    const val SEALED_SEGMENT = SEGMENT + TAG_BYTES
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private val random = SecureRandom()

    fun newHeader(): ByteArray = MAGIC + ByteArray(PREFIX_BYTES).also(random::nextBytes)

    private fun aad(
        id: String,
        header: ByteArray,
    ): ByteArray = "verbatide-recording-v2:$id".toByteArray(Charsets.UTF_8) + header

    private fun nonce(
        header: ByteArray,
        counter: Int,
        last: Boolean,
    ): ByteArray {
        val n = ByteArray(12)
        System.arraycopy(header, MAGIC.size, n, 0, PREFIX_BYTES)
        for (i in 0..3) n[PREFIX_BYTES + i] = (counter ushr (24 - 8 * i)).toByte()
        n[11] = if (last) 1 else 0
        return n
    }

    private fun cipher(
        mode: Int,
        key: SecretKey,
        id: String,
        header: ByteArray,
        counter: Int,
        last: Boolean,
    ): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply {
            init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce(header, counter, last)))
            updateAAD(aad(id, header))
        }

    fun seal(
        key: SecretKey,
        id: String,
        header: ByteArray,
        counter: Int,
        last: Boolean,
        plain: ByteArray,
        length: Int,
    ): ByteArray = cipher(Cipher.ENCRYPT_MODE, key, id, header, counter, last).doFinal(plain, 0, length)

    /** @throws GeneralSecurityException when the segment does not authenticate. */
    fun open(
        key: SecretKey,
        id: String,
        header: ByteArray,
        counter: Int,
        last: Boolean,
        sealed: ByteArray,
        length: Int,
    ): ByteArray = cipher(Cipher.DECRYPT_MODE, key, id, header, counter, last).doFinal(sealed, 0, length)

    /** Plaintext bytes in a file of [fileLength] bytes, or null when no recording has that length. */
    fun plaintextSize(fileLength: Long): Long? {
        val body = fileLength - HEADER_BYTES
        if (body < TAG_BYTES) return null
        val segments = (body + SEALED_SEGMENT - 1) / SEALED_SEGMENT
        val lastLength = body - (segments - 1) * SEALED_SEGMENT
        if (lastLength < TAG_BYTES) return null
        return body - segments * TAG_BYTES
    }
}

/**
 * Seals what is written to it into [out] in 64 KiB segments: at most one
 * segment of plaintext is held, and a full one goes to [out] as soon as more
 * data arrives. [close] seals the final segment (and closes [out]); a stream
 * that is not closed leaves a file that does not open.
 */
internal class SealingOutputStream(
    private val key: SecretKey,
    private val out: OutputStream,
    private val id: String,
) : OutputStream() {
    private val header = RecordingFormat.newHeader()
    private val buffer = ByteArray(RecordingFormat.SEGMENT)
    private var filled = 0
    private var counter = 0
    private var closed = false

    init {
        out.write(header)
    }

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        check(!closed) { "stream closed" }
        var at = off
        val end = off + len
        while (at < end) {
            // A full segment is sealed only once more data follows, so the
            // final one is never empty unless the recording is.
            if (filled == buffer.size) flushSegment(last = false)
            val n = minOf(buffer.size - filled, end - at)
            System.arraycopy(b, at, buffer, filled, n)
            filled += n
            at += n
        }
    }

    private fun flushSegment(last: Boolean) {
        out.write(RecordingFormat.seal(key, id, header, counter, last, buffer, filled))
        counter++
        filled = 0
    }

    override fun flush() = out.flush()

    override fun close() {
        if (closed) return
        closed = true
        try {
            flushSegment(last = true)
            out.flush()
        } finally {
            out.close()
            buffer.fill(0)
        }
    }
}

/** Random-access, read-only bytes of one recording; what playback and re-transcription read from. */
internal abstract class RecordingSource : java.io.Closeable {
    abstract val size: Long

    /** Copies up to [length] bytes from [position] into [target]; the count, or -1 at or past the end. @throws IOException when it cannot be read. */
    abstract fun readAt(
        position: Long,
        target: ByteArray,
        offset: Int,
        length: Int,
    ): Int
}

/** A legacy plain `.wav`. */
internal class PlainRecording(
    file: File,
) : RecordingSource() {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()

    @Synchronized
    override fun readAt(
        position: Long,
        target: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (position >= size) return -1
        raf.seek(position)
        return raf.read(target, offset, minOf(length.toLong(), size - position).toInt())
    }

    override fun close() = raf.close()
}

/**
 * A sealed recording opened for random access. Only the segments a read
 * touches are decrypted, and only the last one is kept, so a recording is never
 * whole in memory unless the caller asks for all of it ([readAll]).
 */
internal class SealedRecording private constructor(
    private val key: SecretKey,
    private val id: String,
    private val raf: RandomAccessFile,
    private val header: ByteArray,
    override val size: Long,
) : RecordingSource() {
    private val segmentCount = ((size + RecordingFormat.SEGMENT - 1) / RecordingFormat.SEGMENT).coerceAtLeast(1).toInt()
    private val sealedBuffer = ByteArray(RecordingFormat.SEALED_SEGMENT)
    private var cachedIndex = -1
    private var cached = ByteArray(0)

    /** The plaintext of segment [index]; checks it authenticates as the [index]th (and last or not) segment. */
    @Synchronized
    private fun segment(index: Int): ByteArray {
        if (index == cachedIndex) return cached
        val last = index == segmentCount - 1
        val start = RecordingFormat.HEADER_BYTES + index.toLong() * RecordingFormat.SEALED_SEGMENT
        val length =
            if (last) {
                (RecordingFormat.HEADER_BYTES + size + segmentCount.toLong() * RecordingFormat.TAG_BYTES - start).toInt()
            } else {
                RecordingFormat.SEALED_SEGMENT
            }
        raf.seek(start)
        raf.readFully(sealedBuffer, 0, length)
        val plain =
            try {
                RecordingFormat.open(key, id, header, index, last, sealedBuffer, length)
            } catch (e: GeneralSecurityException) {
                throw IOException("recording does not open", e)
            }
        cachedIndex = index
        cached = plain
        return plain
    }

    override fun readAt(
        position: Long,
        target: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (position >= size || length <= 0) return -1
        var copied = 0
        var at = position
        val wanted = minOf(length.toLong(), size - position).toInt()
        while (copied < wanted) {
            val index = (at / RecordingFormat.SEGMENT).toInt()
            val inSegment = (at % RecordingFormat.SEGMENT).toInt()
            val plain = segment(index)
            val n = minOf(wanted - copied, plain.size - inSegment)
            System.arraycopy(plain, inSegment, target, offset + copied, n)
            copied += n
            at += n
        }
        return copied
    }

    /** The whole plaintext in one array of exactly its size. */
    fun readAll(): ByteArray {
        require(size <= Int.MAX_VALUE) { "recording too large" }
        val out = ByteArray(size.toInt())
        var at = 0
        while (at < out.size) at += readAt(at.toLong(), out, at, out.size - at)
        return out
    }

    override fun close() {
        raf.close()
        sealedBuffer.fill(0)
        cached = ByteArray(0)
    }

    companion object {
        /**
         * Opens [file] as recording [id], or null when it is not one that opens
         * under [key] and [id]. The final segment is authenticated here, so a
         * file that was cut short is refused up front, not midway through playback.
         */
        fun open(
            key: SecretKey,
            file: File,
            id: String,
        ): SealedRecording? {
            val raf =
                try {
                    RandomAccessFile(file, "r")
                } catch (_: IOException) {
                    return null
                }
            try {
                val plainSize = RecordingFormat.plaintextSize(raf.length()) ?: return null.also { raf.close() }
                val header = ByteArray(RecordingFormat.HEADER_BYTES)
                raf.readFully(header)
                if (!header.copyOfRange(0, RecordingFormat.MAGIC.size).contentEquals(RecordingFormat.MAGIC)) return null.also { raf.close() }
                val source = SealedRecording(key, id, raf, header, plainSize)
                source.segment(source.segmentCount - 1)
                return source
            } catch (_: IOException) {
                raf.close()
                return null
            }
        }
    }
}

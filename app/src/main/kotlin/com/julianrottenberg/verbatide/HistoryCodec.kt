package com.julianrottenberg.verbatide

/**
 * How one history line is written to and read from disk.
 *
 * A line is either plain JSON (it starts with `{`: every version before the
 * data key, and a phone without a working encrypted store) or sealed
 * (`v1:` + base64, see [LocalDataCrypto.sealLine]). Both are read by every
 * codec that can; only a [Sealed] codec writes sealed lines.
 */
internal sealed interface HistoryCodec {
    /** False when nothing may be written: a sealed history whose key cannot be used right now. */
    val writable: Boolean

    /** The line to write for [json]. */
    fun encode(json: String): String

    /** Bytes one entry takes on disk, newline included, for the size cap. [jsonBytes] is its UTF-8 size. */
    fun diskBytes(jsonBytes: Int): Long

    /** The JSON text of [line], or null when it is a sealed line that does not open under this codec. */
    fun decode(line: String): String?

    /** Plain lines, as before the data key; used when the encrypted store is unavailable and nothing sealed exists. */
    data object Plain : HistoryCodec {
        override val writable get() = true

        override fun encode(json: String) = json

        override fun diskBytes(jsonBytes: Int) = jsonBytes + 1L

        override fun decode(line: String): String? = if (isSealed(line)) null else line
    }

    /** Sealed lines under the data key; plain lines still read, and are converted by the next rewrite. */
    class Sealed(
        val crypto: LocalDataCrypto,
    ) : HistoryCodec {
        override val writable get() = true

        override fun encode(json: String) = crypto.sealLine(json)

        // "v1:" + base64(12 + n + 16 bytes) + "\n"
        override fun diskBytes(jsonBytes: Int) = 3L + (jsonBytes + 28L + 2L) / 3L * 4L + 1L

        override fun decode(line: String): String? =
            if (isSealed(line)) {
                try {
                    crypto.openLine(line)
                } catch (_: LocalDataCrypto.Unreadable) {
                    null
                }
            } else {
                line
            }
    }

    /** Sealed data exists but its key cannot be used now: plain lines read, sealed ones are left alone, nothing is written. */
    data object Locked : HistoryCodec {
        override val writable get() = false

        override fun encode(json: String) = throw IllegalStateException("history is locked")

        override fun diskBytes(jsonBytes: Int) = jsonBytes + 1L

        override fun decode(line: String): String? = if (isSealed(line)) null else line
    }

    companion object {
        fun isSealed(line: String): Boolean = LocalDataCrypto.isSealedLine(line)
    }
}

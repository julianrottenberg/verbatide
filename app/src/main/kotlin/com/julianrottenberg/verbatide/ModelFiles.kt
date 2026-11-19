package com.julianrottenberg.verbatide

import java.io.File

/**
 * File lookup inside an extracted sherpa-onnx model directory, shared by the
 * loader ([LocalTranscriber]) and the installer's completeness check
 * ([ModelDownloader.looksComplete]) so the two can never disagree.
 *
 * sherpa-onnx archives name files either bare ("encoder.int8.onnx",
 * "tokens.txt": Parakeet, Moonshine) or with a size prefix
 * ("base-encoder.int8.onnx", "base-tokens.txt": Whisper). Both are accepted.
 */
object ModelFiles {
    /** True when [name] is "<role>…" or "<size>-<role>…". */
    internal fun hasRole(
        name: String,
        role: String,
    ): Boolean = name.startsWith(role) || name.substringAfter('-', "").startsWith(role)

    private fun isModel(name: String) = name.endsWith(".onnx") || name.endsWith(".ort")

    fun tokens(dir: File): File? =
        dir.listFiles()?.firstOrNull { it.isFile && (it.name == "tokens.txt" || it.name.endsWith("-tokens.txt")) }

    /** The model file for [role], preferring the int8 quantized variant. */
    fun find(
        dir: File,
        role: String,
    ): File? {
        val files = dir.listFiles()?.filter { it.isFile && isModel(it.name) && hasRole(it.name, role) }.orEmpty()
        return files.firstOrNull { it.name.contains("int8") } ?: files.firstOrNull()
    }

    /** Pure version of the completeness rule, for tests. */
    internal fun looksComplete(names: List<String>): Boolean {
        val hasTokens = names.any { it == "tokens.txt" || it.endsWith("-tokens.txt") }
        if (!hasTokens) return false
        fun has(role: String) = names.any { isModel(it) && hasRole(it, role) }
        val moonshine = has("preprocess") && has("encode") && has("cached_decode")
        val whisperOrTransducer = has("encoder") && has("decoder")
        val nemoCtc = has("model")
        return moonshine || whisperOrTransducer || nemoCtc
    }
}

/**
 * Splits long audio for models with a fixed window (Whisper: 30 s) at the
 * quietest moment near each boundary, so words are not cut in half.
 */
object AudioChunker {
    private const val WINDOW_MS = 100

    fun split(
        samples: FloatArray,
        sampleRate: Int,
        maxSeconds: Int,
        minSeconds: Int = maxSeconds * 2 / 3,
    ): List<FloatArray> {
        if (samples.size <= maxSeconds * sampleRate) return listOf(samples)
        return ranges(samples.size, sampleRate, maxSeconds, minSeconds) { i -> samples[i].toDouble() }
            .map { samples.copyOfRange(it.first, it.last + 1) }
    }

    /**
     * Chunk boundaries for 16-bit little-endian PCM, as sample index ranges,
     * without converting the whole recording to floats first: the caller
     * converts one chunk at a time (see [LocalTranscriber.transcribePcm]).
     */
    fun pcmRanges(
        pcm: ByteArray,
        sampleRate: Int,
        maxSeconds: Int,
        minSeconds: Int = maxSeconds * 2 / 3,
    ): List<IntRange> = ranges(pcm.size / 2, sampleRate, maxSeconds, minSeconds) { i -> pcmSample(pcm, i).toDouble() }

    /** Sample [i] of 16-bit little-endian PCM, scaled to -1..1. */
    fun pcmSample(
        pcm: ByteArray,
        i: Int,
    ): Float {
        val lo = pcm[i * 2].toInt() and 0xFF
        val hi = pcm[i * 2 + 1].toInt()
        return ((hi shl 8) or lo).toShort().toFloat() / 32768f
    }

    /** Samples [range] of 16-bit PCM as floats. */
    fun pcmToFloats(
        pcm: ByteArray,
        range: IntRange = 0 until pcm.size / 2,
    ): FloatArray = FloatArray(range.last - range.first + 1) { pcmSample(pcm, range.first + it) }

    /** Splits [count] samples at the quietest window between min and max seconds into each chunk. */
    private fun ranges(
        count: Int,
        sampleRate: Int,
        maxSeconds: Int,
        minSeconds: Int,
        sample: (Int) -> Double,
    ): List<IntRange> {
        val max = maxSeconds * sampleRate
        if (count <= max) return listOf(0 until count)
        val min = minSeconds * sampleRate
        val window = sampleRate * WINDOW_MS / 1000
        val out = ArrayList<IntRange>()
        var start = 0
        while (count - start > max) {
            var bestAt = start + max
            var bestEnergy = Double.MAX_VALUE
            var at = start + min
            while (at + window <= start + max) {
                var e = 0.0
                for (i in at until at + window) {
                    val v = sample(i)
                    e += v * v
                }
                if (e < bestEnergy) {
                    bestEnergy = e
                    bestAt = at + window / 2
                }
                at += window / 2
            }
            out += start until bestAt
            start = bestAt
        }
        out += start until count
        return out
    }
}

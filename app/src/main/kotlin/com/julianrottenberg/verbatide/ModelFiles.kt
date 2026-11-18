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
        val max = maxSeconds * sampleRate
        if (samples.size <= max) return listOf(samples)
        val min = minSeconds * sampleRate
        val window = sampleRate * WINDOW_MS / 1000
        val out = ArrayList<FloatArray>()
        var start = 0
        while (samples.size - start > max) {
            // Quietest window between min and max seconds into this chunk.
            var bestAt = start + max
            var bestEnergy = Double.MAX_VALUE
            var at = start + min
            while (at + window <= start + max) {
                var e = 0.0
                for (i in at until at + window) e += samples[i] * samples[i]
                if (e < bestEnergy) {
                    bestEnergy = e
                    bestAt = at + window / 2
                }
                at += window / 2
            }
            out += samples.copyOfRange(start, bestAt)
            start = bestAt
        }
        out += samples.copyOfRange(start, samples.size)
        return out
    }
}

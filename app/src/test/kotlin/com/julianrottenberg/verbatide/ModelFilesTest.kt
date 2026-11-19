package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelFilesTest {
    // File names as they appear in the real k2-fsa release archives.
    private val whisper =
        listOf("base-decoder.onnx", "base-decoder.int8.onnx", "base-encoder.onnx", "base-encoder.int8.onnx", "base-tokens.txt")
    private val moonshine =
        listOf("cached_decode.int8.onnx", "uncached_decode.int8.onnx", "tokens.txt", "preprocess.onnx", "encode.int8.onnx", "README.md")
    private val parakeet = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")

    @Test fun `prefixed whisper archives count as complete`() {
        assertTrue(ModelFiles.looksComplete(whisper))
    }

    @Test fun `moonshine and parakeet count as complete`() {
        assertTrue(ModelFiles.looksComplete(moonshine))
        assertTrue(ModelFiles.looksComplete(parakeet))
    }

    @Test fun `a half-extracted directory is not complete`() {
        assertFalse(ModelFiles.looksComplete(listOf("base-encoder.int8.onnx", "base-tokens.txt")))
        assertFalse(ModelFiles.looksComplete(listOf("encoder.int8.onnx", "decoder.int8.onnx")))
    }

    @Test fun `role matching handles size prefixes without confusing decode and decoder`() {
        assertTrue(ModelFiles.hasRole("base.en-encoder.int8.onnx", "encoder"))
        assertTrue(ModelFiles.hasRole("encoder.int8.onnx", "encoder"))
        assertFalse(ModelFiles.hasRole("uncached_decode.int8.onnx", "decode"))
    }

    @Test fun `find prefers int8 and resolves prefixed whisper files`() {
        val dir = Files.createTempDirectory("model").toFile()
        whisper.forEach { java.io.File(dir, it).writeText("x") }
        assertEquals("base-encoder.int8.onnx", ModelFiles.find(dir, "encoder")!!.name)
        assertEquals("base-decoder.int8.onnx", ModelFiles.find(dir, "decoder")!!.name)
        assertEquals("base-tokens.txt", ModelFiles.tokens(dir)!!.name)
        dir.deleteRecursively()
    }

    @Test fun `short audio is not split`() {
        val one = AudioChunker.split(FloatArray(16_000 * 10), 16_000, maxSeconds = 28)
        assertEquals(1, one.size)
    }

    @Test fun `long audio is split at the quietest point and loses nothing`() {
        val rate = 16_000
        // 70 s of "speech" with a silent gap at 25 s and at 50 s.
        val s = FloatArray(rate * 70) { 0.5f }
        for (i in rate * 25 until rate * 25 + rate / 5) s[i] = 0f
        for (i in rate * 50 until rate * 50 + rate / 5) s[i] = 0f
        val parts = AudioChunker.split(s, rate, maxSeconds = 28)
        assertEquals(s.size, parts.sumOf { it.size })
        assertTrue(parts.all { it.size <= rate * 28 })
        // The first cut lands inside the first silent gap.
        val firstCut = parts[0].size
        assertTrue("cut at $firstCut", firstCut in rate * 25..rate * 25 + rate / 5)
    }

    @Test fun `pcm chunking cuts where float chunking does, and converts exactly`() {
        val rate = 16_000
        val s = FloatArray(rate * 70) { 0.5f }
        for (i in rate * 25 until rate * 25 + rate / 5) s[i] = 0f
        for (i in rate * 50 until rate * 50 + rate / 5) s[i] = 0f
        // The same signal as 16-bit little-endian PCM.
        val pcm = ByteArray(s.size * 2)
        for (i in s.indices) {
            val v = (s[i] * 32768f).toInt().coerceIn(-32768, 32767)
            pcm[i * 2] = (v and 0xFF).toByte()
            pcm[i * 2 + 1] = (v shr 8).toByte()
        }
        val floatCuts = AudioChunker.split(s, rate, maxSeconds = 28).map { it.size }
        val pcmRanges = AudioChunker.pcmRanges(pcm, rate, maxSeconds = 28)
        assertEquals(floatCuts, pcmRanges.map { it.last - it.first + 1 })
        assertEquals(0, pcmRanges.first().first)
        assertEquals(s.size - 1, pcmRanges.last().last)
        // Contiguous: every sample in exactly one chunk.
        pcmRanges.zipWithNext { a, b -> assertEquals(a.last + 1, b.first) }
        val r = pcmRanges[1]
        val chunk = AudioChunker.pcmToFloats(pcm, r)
        org.junit.Assert.assertArrayEquals(s.copyOfRange(r.first, r.last + 1), chunk, 1e-4f)
    }

    @Test fun `whisper language - english models stay english, multilingual ones detect or use the pinned language`() {
        assertEquals("en", LocalTranscriber.whisperLanguage("sherpa-onnx-whisper-base.en", "de"))
        assertEquals("", LocalTranscriber.whisperLanguage("sherpa-onnx-whisper-base", "auto"))
        assertEquals("de", LocalTranscriber.whisperLanguage("sherpa-onnx-whisper-base", "de"))
    }

    @Test fun `only loadable model directories count as installed`() {
        val models = Files.createTempDirectory("models").toFile()
        val catalog = MODEL_CATALOG.first().archive
        // A marker but no model files: not installed.
        File(models, catalog).apply { mkdirs() }.resolve(".complete").writeText(catalog)
        // A hand-pushed whisper model with all its files: installed.
        File(models, "my-whisper").apply {
            mkdirs()
            resolve("tiny-tokens.txt").writeText("x")
            resolve("tiny-encoder.int8.onnx").writeText("x")
            resolve("tiny-decoder.int8.onnx").writeText("x")
        }
        // An extraction cut off after the first graph: not installed.
        File(models, "half-done").apply {
            mkdirs()
            resolve("tokens.txt").writeText("x")
            resolve("encoder.onnx").writeText("x")
        }
        assertEquals(listOf("my-whisper"), LocalTranscriber.installedModels(models))
        models.deleteRecursively()
    }
}

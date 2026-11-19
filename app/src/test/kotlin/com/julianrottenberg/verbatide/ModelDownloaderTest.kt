package com.julianrottenberg.verbatide

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

class ModelDownloaderTest {

    @Test fun `extracts tar bz2 with nested files`() {
        withTempDir { tmp ->
            val archive = File(tmp, "test.tar.bz2")
            val outDir = File(tmp, "out")

            writeTarBz2(archive, mapOf(
                "mymodel/tokens.txt" to "hello\nworld",
                "mymodel/encoder.onnx" to "fake-onnx-data",
            ))

            ModelDownloader.extractTarBz2(archive, outDir)

            assertTrue(File(outDir, "mymodel").isDirectory)
            assertEquals("hello\nworld", File(outDir, "mymodel/tokens.txt").readText())
            assertEquals("fake-onnx-data", File(outDir, "mymodel/encoder.onnx").readText())
        }
    }

    @Test fun `rejects path traversal`() {
        withTempDir { tmp ->
            val archive = File(tmp, "evil.tar.bz2")
            writeTarBz2(archive, mapOf("../evil.txt" to "gotcha"))

            assertThrows(IllegalArgumentException::class.java) {
                ModelDownloader.extractTarBz2(archive, File(tmp, "out"))
            }
        }
    }

    @Test fun `catalog has expected structure`() {
        assertEquals(5, MODEL_CATALOG.size)
        assertTrue(MODEL_CATALOG.any { it.recommended })
        // Every shipped model is pinned: a changed or tampered archive is refused.
        assertTrue(MODEL_CATALOG.all { it.sha256?.matches(Regex("^[0-9a-f]{64}$")) == true })
        assertTrue(MODEL_CATALOG.all { (it.sizeBytes ?: 0) > 0 })
        assertEquals(MODEL_CATALOG.size, MODEL_CATALOG.map { it.archive }.toSet().size)
        assertTrue(MODEL_CATALOG.all { it.archive.startsWith("sherpa-onnx-") })
        assertTrue(MODEL_CATALOG.all { it.sizeMb > 0 })
    }

    // --- install robustness ------------------------------------------------

    @Test fun `a bare directory is not installed, a complete legacy one is adopted`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0].copy(sha256 = null, sizeBytes = null)
            val dir = File(tmp, model.archive).apply { mkdirs() }
            File(dir, "partial.bin").writeText("x")
            assertFalse(ModelDownloader.isInstalled(tmp, model))

            File(dir, "tokens.txt").writeText("a\nb")
            File(dir, "encoder.onnx").writeText("fake")
            // One graph is not a model: a killed extraction could stop here.
            assertFalse(ModelDownloader.isInstalled(tmp, model))

            File(dir, "decoder.onnx").writeText("fake")
            assertTrue("complete legacy install should count", ModelDownloader.isInstalled(tmp, model))
            assertEquals(model.archive, File(dir, ModelDownloader.MARKER).readText().trim())
        }
    }

    @Test fun `install writes the marker and leaves no staging directory`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0].copy(sha256 = null, sizeBytes = null)
            val modelsDir = File(tmp, "models")
            val archive = File(tmp, "model.tar.bz2")
            writeTarBz2(archive, modelEntries(model))

            val result = ModelDownloader.install(archive, modelsDir, model)

            assertTrue(result.exceptionOrNull()?.message ?: "", result.isSuccess)
            assertTrue(File(modelsDir, "${model.archive}/tokens.txt").isFile)
            assertEquals(model.archive, File(modelsDir, "${model.archive}/${ModelDownloader.MARKER}").readText().trim())
            assertFalse("staging directory left behind", tmp.listFiles()!!.any { it.name.startsWith(".model-staging-") })
            assertTrue(ModelDownloader.isInstalled(modelsDir, model))
        }
    }

    @Test fun `an incomplete archive never reaches the final path`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0].copy(sha256 = null, sizeBytes = null)
            val modelsDir = File(tmp, "models")
            val archive = File(tmp, "model.tar.bz2")
            writeTarBz2(archive, mapOf("${model.archive}/tokens.txt" to "only tokens"))

            val result = ModelDownloader.install(archive, modelsDir, model)

            assertTrue(result.isFailure)
            assertFalse(File(modelsDir, model.archive).exists())
            assertFalse(ModelDownloader.isInstalled(modelsDir, model))
        }
    }

    @Test fun `sha mismatch deletes the archive and installs nothing`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0].copy(sha256 = null, sizeBytes = null)
            val modelsDir = File(tmp, "models")
            val archive = File(tmp, "model.tar.bz2")
            writeTarBz2(archive, modelEntries(model))
            val bad = model.copy(sha256 = "0".repeat(64))

            val result = ModelDownloader.install(archive, modelsDir, bad)

            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()!!.message!!.contains("SHA-256"))
            assertFalse("mismatched archive must be gone", archive.exists())
            assertFalse(File(modelsDir, model.archive).exists())
        }
    }

    @Test fun `sha match installs`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0].copy(sha256 = null, sizeBytes = null)
            val modelsDir = File(tmp, "models")
            val archive = File(tmp, "model.tar.bz2")
            writeTarBz2(archive, modelEntries(model))
            val pinned = model.copy(sha256 = ModelDownloader.sha256(archive))

            val result = ModelDownloader.install(archive, modelsDir, pinned)

            assertTrue(result.exceptionOrNull()?.message ?: "", result.isSuccess)
            assertTrue(ModelDownloader.isInstalled(modelsDir, pinned))
        }
    }

    @Test fun `second download attaches instead of starting another`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0].copy(sha256 = null, sizeBytes = null)
            val modelsDir = File(tmp, "models")
            val cache = File(tmp, "cache").apply { mkdirs() }
            val source = File(tmp, "source.tar.bz2")
            writeTarBz2(source, modelEntries(model))

            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val fetches = java.util.concurrent.atomic.AtomicInteger()
            val fetch: (String, File, (Float) -> Unit) -> Unit = { _, dest, _ ->
                fetches.incrementAndGet()
                entered.countDown()
                release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                source.copyTo(dest, overwrite = true)
            }

            val firstDone = java.util.concurrent.CountDownLatch(1)
            val secondDone = java.util.concurrent.CountDownLatch(1)
            val secondLast = java.util.concurrent.atomic.AtomicReference<DownloadState?>(null)
            val firstLast = java.util.concurrent.atomic.AtomicReference<DownloadState?>(null)

            assertTrue(ModelDownloader.download(model, modelsDir, cache, {
                firstLast.set(it)
                if (it is DownloadState.Done) firstDone.countDown()
            }, async = true, fetch = fetch))
            assertTrue(entered.await(10, java.util.concurrent.TimeUnit.SECONDS))

            assertFalse(ModelDownloader.download(model, modelsDir, cache, {
                secondLast.set(it)
                if (it is DownloadState.Done) secondDone.countDown()
            }, async = true, fetch = fetch))

            // Attaching reports the state that is already running, straight away.
            assertTrue(secondLast.get() is DownloadState.Downloading)

            release.countDown()
            assertTrue("first ended as " + firstLast.get(), firstDone.await(20, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(secondDone.await(20, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, fetches.get())
            assertTrue(ModelDownloader.isInstalled(modelsDir, model))
        }
    }

    @Test fun `display size prefers the explicit value`() {
        val model = MODEL_CATALOG[0].copy(sizeBytes = null)
        assertEquals("${model.sizeMb} MB", model.displaySize)
        assertEquals("1.5 MB", model.copy(sizeBytes = 1_572_864L).displaySize)
        assertEquals("≈ 465 MB", model.copy(sizeLabel = "≈ 465 MB").displaySize)
    }

    private fun modelEntries(model: Model): Map<String, String> =
        mapOf(
            "${model.archive}/tokens.txt" to "a\nb",
            "${model.archive}/encoder.onnx" to "fake-onnx",
            "${model.archive}/decoder.onnx" to "fake-onnx",
        )

    // -- helpers --

    private fun withTempDir(block: (File) -> Unit) {
        val tmp = Files.createTempDirectory("model-test").toFile()
        try { block(tmp) } finally { tmp.deleteRecursively() }
    }

    private fun writeTarBz2(file: File, entries: Map<String, String>) {
        TarArchiveOutputStream(BZip2CompressorOutputStream(FileOutputStream(file))).use { tar ->
            for ((name, content) in entries) {
                val bytes = content.toByteArray()
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = bytes.size.toLong() })
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
    }

    @Test fun `a truncated archive is refused by its pinned size`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0].copy(sha256 = null, sizeBytes = 999_999L)
            val archive = File(tmp, "model.tar.bz2")
            writeTarBz2(archive, modelEntries(model))
            val result = ModelDownloader.install(archive, File(tmp, "models"), model)
            assertTrue(result.isFailure)
            assertFalse("a bad archive must not stay around", archive.exists())
        }
    }

    @org.junit.Test fun `the recommended model follows the phone's language`() {
        org.junit.Assert.assertEquals("sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8", recommendedModel("en").archive)
        org.junit.Assert.assertEquals("sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", recommendedModel("de").archive)
        org.junit.Assert.assertEquals("sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", recommendedModel("pt-BR").archive)
        org.junit.Assert.assertEquals("sherpa-onnx-whisper-base", recommendedModel("ja").archive)
    }

    @Test fun `too little space stops before downloading and says how much is needed`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0]
            var fetched = false
            var last: DownloadState? = null
            ModelDownloader.download(
                model,
                File(tmp, "models"),
                File(tmp, "cache").apply { mkdirs() },
                { last = it },
                async = false,
                freeBytes = { 10L * 1024 * 1024 },
            ) { _, _, _ -> fetched = true }
            val error = last as DownloadState.Error
            assertEquals(DownloadState.Error.Reason.NO_SPACE, error.reason)
            assertEquals(10L, error.freeMb)
            assertTrue(error.neededMb > model.sizeMb)
            assertFalse("nothing is fetched without room for it", fetched)
        }
    }

    @Test fun `a download that fails verification is reported as such`() {
        withTempDir { tmp ->
            val model = MODEL_CATALOG[0].copy(sha256 = "0".repeat(64), sizeBytes = null)
            val source = File(tmp, "source.tar.bz2")
            writeTarBz2(source, modelEntries(model))
            var last: DownloadState? = null
            ModelDownloader.download(model, File(tmp, "models"), File(tmp, "cache").apply { mkdirs() }, { last = it }, async = false) { _, dest, _ ->
                source.copyTo(dest, overwrite = true)
            }
            assertEquals(DownloadState.Error.Reason.VERIFY, (last as DownloadState.Error).reason)
        }
    }
}

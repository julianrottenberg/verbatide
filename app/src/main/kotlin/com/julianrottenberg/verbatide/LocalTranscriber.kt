package com.julianrottenberg.verbatide

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.*
import java.io.File

/**
 * Local on-device transcription via sherpa-onnx. Models live in the app's
 * private `files/models/<archive>/` directory (see [ModelDownloader]).
 */
class LocalTranscriber private constructor(
    private val recognizer: OfflineRecognizer,
    /** Longest audio one decode may take; Whisper only reads 30 s per pass. */
    private val maxChunkSeconds: Int?,
) {
    /**
     * Transcribe raw PCM float samples. Blocking: call from a background thread.
     *
     * Whisper models decode at most 30 seconds per pass and silently drop the
     * rest, so longer audio is split at quiet moments ([AudioChunker]) and the
     * pieces are joined. Transducer and CTC models take the whole recording.
     */
    fun transcribe(
        samples: FloatArray,
        sampleRate: Int = 16000,
        stillWanted: () -> Boolean = { true },
    ): String {
        val limit = maxChunkSeconds
        if (limit == null || samples.size <= limit * sampleRate) return decode(samples, sampleRate)
        // A cancelled dictation stops at the next chunk boundary instead of
        // decoding minutes of audio nobody wants (and holding the engine).
        val out = StringBuilder()
        for (chunk in AudioChunker.split(samples, sampleRate, maxSeconds = limit - 2)) {
            if (!stillWanted()) return out.toString().trim()
            val text = decode(chunk, sampleRate)
            if (text.isNotBlank()) out.append(text).append(' ')
        }
        return out.toString().trim()
    }

    /**
     * Like [transcribe], from 16-bit PCM. Whisper audio is split on the PCM
     * and each chunk converted on its own, so a long recording never exists
     * as one float array (twice the size of the PCM) on the Java heap; other
     * models take the whole recording, so they get one conversion.
     */
    fun transcribePcm(
        pcm: ByteArray,
        sampleRate: Int = 16000,
        stillWanted: () -> Boolean = { true },
    ): String {
        val limit = maxChunkSeconds
        if (limit == null || pcm.size / 2 <= limit * sampleRate) return decode(AudioChunker.pcmToFloats(pcm), sampleRate)
        val out = StringBuilder()
        for (range in AudioChunker.pcmRanges(pcm, sampleRate, maxSeconds = limit - 2)) {
            if (!stillWanted()) return out.toString().trim()
            val text = decode(AudioChunker.pcmToFloats(pcm, range), sampleRate)
            if (text.isNotBlank()) out.append(text).append(' ')
        }
        return out.toString().trim()
    }

    private fun decode(samples: FloatArray, sampleRate: Int): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, sampleRate)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    /** Free the native recognizer. The instance must not be used afterwards. */
    fun release() = recognizer.release()

    companion object {
        private const val TAG = "LocalTranscriber"

        /** Find available model dirs under the app's files/models/ dir */
        fun availableModels(ctx: Context): List<String> = installedModels(File(ctx.filesDir, "models"))

        /**
         * Model directories that can actually be loaded: a catalog model only
         * when [ModelDownloader.isInstalled] accepts it (completion marker, or
         * every file its family needs), any other directory (one pushed by
         * hand) only when its files are complete. A half-extracted or damaged
         * directory is not "installed", so Home never reports a model as
         * ready that the next dictation cannot load.
         */
        internal fun installedModels(modelsDir: File): List<String> {
            val dirs = modelsDir.listFiles()?.filter { it.isDirectory } ?: return emptyList()
            return dirs
                .filter { dir ->
                    val catalog = MODEL_CATALOG.firstOrNull { it.archive == dir.name }
                    if (catalog != null) ModelDownloader.isInstalled(modelsDir, catalog) else ModelDownloader.looksComplete(dir)
                }.map { it.name }
        }

        /**
         * The model the app will use: the one chosen in settings if it is
         * installed, else the first installed model in catalog order. Every
         * place that names "the on-device model" (the engine, Home, history)
         * resolves it here, so they cannot disagree after a delete or import.
         */
        fun resolveModel(ctx: Context): String {
            val installed = availableModels(ctx)
            if (installed.isEmpty()) return ""
            val chosen = AppPrefs.of(ctx).getString(AppPrefs.KEY_MODEL_NAME, "").orEmpty()
            return chosen.takeIf { it in installed }
                ?: MODEL_CATALOG.map { it.archive }.firstOrNull { it in installed }
                ?: installed.first()
        }

        /**
         * Longest piece of audio one decode gets. Whisper reads 30 s per pass
         * and drops the rest. The others accept a whole recording, but one
         * 13-minute pass holds every frame's features in native memory at
         * once and shows nothing until the end; splitting at quiet points
         * keeps memory flat and lets a cancel stop between pieces. Moonshine
         * is trained on short utterances, so it gets short pieces too.
         */
        internal fun chunkSecondsFor(config: OfflineModelConfig): Int =
            when {
                config.modelType == "whisper" -> 30
                config.moonshine.preprocessor.isNotEmpty() -> 30
                else -> 90
            }

        /** Create a LocalTranscriber for the given model directory name. Returns null on failure. */
        fun create(ctx: Context, modelName: String): LocalTranscriber? {
            val modelDir = File(ctx.filesDir, "models/$modelName")
            if (!modelDir.exists()) {
                Log.e(TAG, "Model dir not found: $modelDir")
                return null
            }

            val pinned = AppPrefs.of(ctx)
                .getString(AppPrefs.KEY_STT_LANGUAGE, "auto").orEmpty()
            val config = detectModelConfig(modelDir, whisperLanguage(modelName, pinned)) ?: run {
                Log.e(TAG, "Could not detect model type in $modelDir")
                return null
            }

            return try {
                val recognizer = OfflineRecognizer(assetManager = null, config = config)
                Log.i(TAG, "Loaded model: $modelName")
                LocalTranscriber(recognizer, chunkSecondsFor(config.modelConfig))
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load model: ${e.message}")
                null
            }
        }

        /**
         * Decoder threads: the big cores of a modern phone, but never all of
         * them, so the app the user is typing into stays responsive. Two
         * threads (the old fixed value) left most of an 8-core SoC idle and
         * made on-device dictation noticeably slower than it needs to be.
         */
        private val threads: Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

        /** Auto-detect model type from files present in the directory. */
        /**
         * Language for a Whisper model. sherpa-onnx defaults to "en", which
         * made the multilingual model transcribe every language as English.
         * English-only (".en") models keep "en"; multilingual ones use the
         * pinned language, or "" to let Whisper detect it.
         */
        internal fun whisperLanguage(
            modelName: String,
            pinned: String,
        ): String =
            when {
                modelName.contains(".en") -> "en"
                pinned.isBlank() || pinned == "auto" -> ""
                else -> pinned
            }

        private fun detectModelConfig(
            dir: File,
            whisperLanguage: String,
        ): OfflineRecognizerConfig? {
            val p = dir.absolutePath
            // Whisper archives prefix every file with the model size
            // ("base-tokens.txt", "base-encoder.int8.onnx"); the old
            // detection only knew the bare names, so Whisper never loaded.
            val tokens = ModelFiles.tokens(dir)?.absolutePath ?: return null

            // Moonshine (has preprocess.onnx)
            if (ModelFiles.find(dir, "preprocess") != null) {
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        moonshine = OfflineMoonshineModelConfig(
                            preprocessor = findFile(p, "preprocess") ?: return null,
                            encoder = findFile(p, "encode") ?: return null,
                            uncachedDecoder = findFile(p, "uncached_decode") ?: return null,
                            cachedDecoder = findFile(p, "cached_decode") ?: return null,
                        ),
                        tokens = tokens,
                        numThreads = threads,
                    )
                )
            }

            // Whisper (has encoder + decoder, no joiner)
            val whisperEncoder = findFile(p, "encoder")
            val whisperDecoder = findFile(p, "decoder")
            if (whisperEncoder != null && whisperDecoder != null && findFile(p, "joiner") == null) {
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        whisper = OfflineWhisperModelConfig(
                            encoder = whisperEncoder,
                            decoder = whisperDecoder,
                            language = whisperLanguage,
                            task = "transcribe",
                        ),
                        tokens = tokens,
                        numThreads = threads,
                        modelType = "whisper",
                    )
                )
            }

            // NeMo transducer / Parakeet TDT (has encoder + decoder + joiner)
            val encoder = findFile(p, "encoder")
            val decoder = findFile(p, "decoder")
            val joiner = findFile(p, "joiner")
            if (encoder != null && decoder != null && joiner != null) {
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(
                            encoder = encoder,
                            decoder = decoder,
                            joiner = joiner,
                        ),
                        tokens = tokens,
                        numThreads = threads,
                        modelType = "nemo_transducer",
                    )
                )
            }

            // NeMo CTC (single model.onnx / model.int8.onnx)
            val ctcModel = findFile(p, "model")
            if (ctcModel != null) {
                return OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        nemo = OfflineNemoEncDecCtcModelConfig(model = ctcModel),
                        tokens = tokens,
                        numThreads = threads,
                    )
                )
            }

            return null
        }

        /** First model file for [prefix], int8 preferred. See [ModelFiles.find]. */
        private fun findFile(dir: String, prefix: String): String? = ModelFiles.find(File(dir), prefix)?.absolutePath
    }
}

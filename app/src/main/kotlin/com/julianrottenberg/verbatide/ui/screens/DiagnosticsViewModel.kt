package com.julianrottenberg.verbatide.ui.screens

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.julianrottenberg.verbatide.BenchmarkRunner
import com.julianrottenberg.verbatide.DownloadState
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.LocalTranscriber
import com.julianrottenberg.verbatide.LogStore
import com.julianrottenberg.verbatide.MODEL_CATALOG
import com.julianrottenberg.verbatide.Model
import com.julianrottenberg.verbatide.ModelDownloader
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.QuotaChecker
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.ui.mainPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/** The benchmark's confirmation inputs, gathered off the main thread. */
class BenchmarkPlan(
    val wav: ByteArray,
    val rawText: String,
    val sttCount: Int,
    val chatCount: Int,
    val localCount: Int,
    val missing: List<Model>,
) {
    val seconds: Double get() = SettingsLogic.audioSeconds(wav.size)
}

sealed interface BenchmarkState {
    data object Idle : BenchmarkState

    /** Starting: reading history and audio. */
    data object Preparing : BenchmarkState

    data object NoAudio : BenchmarkState

    data class Confirm(
        val plan: BenchmarkPlan,
    ) : BenchmarkState

    data class OfferInstall(
        val plan: BenchmarkPlan,
    ) : BenchmarkState

    data class Installing(
        val label: String,
        val done: Int,
        val total: Int,
        val cancelling: Boolean = false,
    ) : BenchmarkState

    data class Running(
        val message: String,
        val cancelling: Boolean = false,
    ) : BenchmarkState
}

/**
 * Holds usage-check and benchmark state so neither is lost on rotation or when
 * the screen leaves composition. Blocking work runs on Dispatchers.IO.
 */
class DiagnosticsViewModel(
    app: Application,
) : AndroidViewModel(app) {
    private val prefs = app.mainPrefs()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _bench = MutableStateFlow<BenchmarkState>(BenchmarkState.Idle)
    val bench: StateFlow<BenchmarkState> = _bench.asStateFlow()

    private val _report = MutableStateFlow<BenchmarkRunner.Report?>(null)
    val report: StateFlow<BenchmarkRunner.Report?> = _report.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val cancelled = AtomicBoolean(false)

    private fun str(
        @StringRes id: Int,
        vararg args: Any,
    ): String = getApplication<Application>().getString(id, *args)

    // --- Usage check ---

    fun checkUsageNow() {
        if (!_checking.compareAndSet(expect = false, update = true)) return
        // QuotaChecker runs its probe on its own thread and calls back on the main thread.
        QuotaChecker.checkNow(getApplication()) { summary ->
            _checking.value = false
            _messages.trySend(summary.replaceFirstChar { it.uppercase() })
        }
    }

    // --- Benchmark ---

    val benchmarkActive: Boolean
        get() =
            _bench.value.let {
                it is BenchmarkState.Preparing || it is BenchmarkState.Installing || it is BenchmarkState.Running
            }

    fun startBenchmark() {
        if (benchmarkActive) {
            _messages.trySend(str(R.string.benchmark_already_running))
            return
        }
        // The benchmark loads on-device models one after another; a dictation
        // in progress may hold its own. One at a time.
        val dictation = com.julianrottenberg.verbatide.WhisperAccessibilityService.instance?.currentState
        if (dictation != null && dictation != com.julianrottenberg.verbatide.WhisperAccessibilityService.State.IDLE) {
            _messages.trySend(str(R.string.benchmark_dictation_running))
            return
        }
        _bench.value = BenchmarkState.Preparing
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            try {
                val source = HistoryManager.latestWithRecording(ctx)
                val wav = source?.let { RecordingStore.read(ctx, it.recording) }
                if (source == null || wav == null || wav.isEmpty()) {
                    _bench.value = BenchmarkState.NoAudio
                    return@launch
                }
                val sttCount =
                    BenchmarkRunner
                        .candidates(
                            ProviderConfig.chain(prefs, ProviderConfig.Purpose.STT),
                            ProviderConfig.sttProviders,
                            { SecurePrefs.getSttApiKey(ctx, it).isNotBlank() },
                            { ProviderConfig.isReady(prefs, ProviderConfig.Purpose.STT, it) },
                        ).size
                val chatCount =
                    BenchmarkRunner
                        .candidates(
                            ProviderConfig.chain(prefs, ProviderConfig.Purpose.CHAT),
                            ProviderConfig.chatProviders,
                            { SecurePrefs.getChatApiKey(ctx, it).isNotBlank() },
                            { ProviderConfig.isReady(prefs, ProviderConfig.Purpose.CHAT, it) },
                        ).size
                val plan =
                    BenchmarkPlan(
                        wav = wav,
                        rawText = source.rawText.ifBlank { source.text },
                        sttCount = sttCount,
                        chatCount = chatCount,
                        localCount = LocalTranscriber.availableModels(ctx).size,
                        missing = MODEL_CATALOG.filter { !ModelDownloader.isInstalled(ctx, it) },
                    )
                _bench.value = BenchmarkState.Confirm(plan)
            } catch (e: Exception) {
                _bench.value = BenchmarkState.Idle
                fail("Could not start the benchmark", R.string.benchmark_start_failed, e)
            }
        }
    }

    /** User confirmed the run. Offer missing models first, or go straight to the run. */
    fun confirmRun(plan: BenchmarkPlan) {
        if (plan.missing.isEmpty()) runBenchmark(plan) else _bench.value = BenchmarkState.OfferInstall(plan)
    }

    fun skipInstall(plan: BenchmarkPlan) = runBenchmark(plan)

    /** Closes [prompt] only if it is still showing; a confirm that moved on keeps its new state. */
    fun dismissPrompt(prompt: BenchmarkState) {
        _bench.compareAndSet(prompt, BenchmarkState.Idle)
    }

    fun clearReport() {
        _report.value = null
    }

    /** Cancels between steps; a request already in flight finishes first. */
    fun cancelBenchmark() {
        cancelled.set(true)
        _bench.value =
            when (val s = _bench.value) {
                is BenchmarkState.Installing -> s.copy(cancelling = true)
                is BenchmarkState.Running -> s.copy(cancelling = true)
                else -> s
            }
    }

    fun installThenRun(plan: BenchmarkPlan) {
        cancelled.set(false)
        val missing = plan.missing
        _bench.value = BenchmarkState.Installing(str(R.string.benchmark_starting), 0, missing.size)
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val failures = ArrayList<String>()
            for ((i, model) in missing.withIndex()) {
                if (cancelled.get()) break
                _bench.value = BenchmarkState.Installing(str(R.string.benchmark_installing_progress, model.name, i + 1, missing.size), i, missing.size)
                val latch = CountDownLatch(1)
                var outcome: DownloadState? = null
                ModelDownloader.download(ctx, model) { state ->
                    when (state) {
                        is DownloadState.Downloading ->
                            _bench.value =
                                BenchmarkState.Installing(
                                    str(
                                        R.string.benchmark_installing_percent,
                                        model.name,
                                        i + 1,
                                        missing.size,
                                        (state.progress * 100).toInt(),
                                    ),
                                    i,
                                    missing.size,
                                    cancelled.get(),
                                )
                        DownloadState.Done, is DownloadState.Error -> {
                            outcome = state
                            latch.countDown()
                        }
                        else -> Unit
                    }
                }
                latch.await()
                (outcome as? DownloadState.Error)?.let { failures += "${model.name}: ${it.message}" }
            }
            failures.forEach { LogStore.add("bench", "Model install failed: ${SecurePrefs.redact(it)}") }
            if (failures.isNotEmpty()) {
                _messages.trySend(getApplication<android.app.Application>().resources.getQuantityString(R.plurals.benchmark_install_failed, failures.size, failures.size, SecurePrefs.redact(failures.first())))
            }
            if (cancelled.get()) {
                _bench.value = BenchmarkState.Idle
            } else {
                runBenchmark(plan)
            }
        }
    }

    private fun runBenchmark(plan: BenchmarkPlan) {
        cancelled.set(false)
        _bench.value = BenchmarkState.Running(str(R.string.benchmark_starting))
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val result =
                try {
                    BenchmarkRunner.run(
                        ctx,
                        plan.wav,
                        plan.rawText,
                        onProgress = { msg -> _bench.value = BenchmarkState.Running(msg, cancelled.get()) },
                        isCancelled = { cancelled.get() },
                    )
                } catch (e: Exception) {
                    fail("Benchmark failed", R.string.benchmark_failed, e)
                    null
                }
            _bench.value = BenchmarkState.Idle
            if (result != null) {
                LogStore.add("bench", "Benchmark finished: ${result.samples.count { it.ok }}/${result.samples.size} ok")
                if (cancelled.get()) {
                    _messages.trySend(str(R.string.benchmark_cancelled))
                }
                _report.value = result
            }
        }
    }

    private fun fail(
        what: String,
        @StringRes messageRes: Int,
        e: Exception,
    ) {
        val reason = SecurePrefs.redact(e.message ?: e.javaClass.simpleName)
        // The log line stays English and stable; the snackbar follows the app language.
        LogStore.add("bench", "$what: $reason")
        _messages.trySend(str(messageRes, reason))
    }
}

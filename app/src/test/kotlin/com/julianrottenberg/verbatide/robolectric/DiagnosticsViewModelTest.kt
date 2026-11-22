package com.julianrottenberg.verbatide.robolectric

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.LogStore
import com.julianrottenberg.verbatide.MODEL_CATALOG
import com.julianrottenberg.verbatide.ModelDownloader
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.TranscriberClient
import com.julianrottenberg.verbatide.ui.screens.BenchmarkPlan
import com.julianrottenberg.verbatide.ui.screens.BenchmarkState
import com.julianrottenberg.verbatide.ui.screens.DiagnosticsViewModel
import com.julianrottenberg.verbatide.ui.screens.SettingsLogic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Diagnostics screen's state holder: the usage check and the benchmark's
 * state machine (preparing, confirming, offering model installs, running,
 * cancelling). HTTP is answered by stubbed clients.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class DiagnosticsViewModelTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(app)

    private val scope = CoroutineScope(Dispatchers.Default)
    private lateinit var vm: DiagnosticsViewModel
    private val messages = CopyOnWriteArrayList<String>()
    private var collector: Job? = null

    private lateinit var originalStt: OkHttpClient
    private lateinit var originalDownloader: OkHttpClient
    private val sttCalls = CopyOnWriteArrayList<String>()
    private val downloadCalls = CopyOnWriteArrayList<String>()
    private var sttGate: CountDownLatch? = null
    private var downloadGate: CountDownLatch? = null

    @Before
    fun setUp() {
        SecurePrefs.allowPlaintext(app)
        // No Android Keystore under Robolectric: History is kept unencrypted, which the user agreed to.
        LocalData.allowPlain(app)
        originalStt = TranscriberClient.client
        originalDownloader = ModelDownloader.client
        TranscriberClient.client =
            stub { request ->
                sttCalls += request.url.host
                sttGate?.await(10, TimeUnit.SECONDS)
                200 to """{"text":"hello from the stub"}"""
            }
        ModelDownloader.client =
            stub { request ->
                downloadCalls += request.url.toString()
                downloadGate?.await(10, TimeUnit.SECONDS)
                404 to "{}"
            }
        vm = DiagnosticsViewModel(app)
        collector = scope.launch(start = CoroutineStart.UNDISPATCHED) { vm.messages.collect { messages += it } }
    }

    @After
    fun tearDown() {
        sttGate?.countDown()
        downloadGate?.countDown()
        TranscriberClient.client = originalStt
        ModelDownloader.client = originalDownloader
        collector?.cancel()
        scope.cancel()
    }

    private fun stub(answer: (okhttp3.Request) -> Pair<Int, String>) =
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val (code, body) = answer(request)
                Response
                    .Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("m")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build()

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for: $what (bench=${vm.bench.value}, messages=$messages)" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    private fun str(
        id: Int,
        vararg a: Any,
    ) = app.getString(id, *a)

    private fun wav(pcmBytes: Int = 64_000) = ByteArray(44 + pcmBytes)

    private fun groqStt() {
        SecurePrefs.putSttApiKey(app, "stt-key", Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
    }

    /** A dictation with its audio kept, as the benchmark wants it. */
    private fun keepADictation(
        text: String = "cleaned text",
        raw: String = "",
        audio: ByteArray = wav(),
    ): HistoryEntry {
        prefs.edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, true).commit()
        val id = "rec-" + System.nanoTime()
        assertEquals(id, RecordingStore.save(app, id, audio))
        val e = HistoryEntry(ts = System.currentTimeMillis(), text = text, provider = "groq", rawText = raw, recording = id)
        assertTrue(HistoryManager.append(app, e, HistoryManager.epoch()))
        return e
    }

    private fun plan(
        missing: List<com.julianrottenberg.verbatide.Model> = emptyList(),
        audio: ByteArray = wav(),
        raw: String = "",
    ) = BenchmarkPlan(audio, raw, sttCount = 1, chatCount = 0, localCount = 0, missing = missing)

    private fun prepared(): BenchmarkState.Confirm {
        vm.startBenchmark()
        await("confirm") { vm.bench.value is BenchmarkState.Confirm }
        return vm.bench.value as BenchmarkState.Confirm
    }

    // ---- usage check ----------------------------------------------------------------------------

    @Test fun `the usage check reports its summary, capitalised, and is busy until it answers`() {
        assertFalse(vm.checking.value)

        vm.checkUsageNow()
        assertTrue(vm.checking.value)
        vm.checkUsageNow()
        await("answer") { messages.isNotEmpty() }

        assertFalse(vm.checking.value)
        assertEquals("a second tap while checking is ignored", 1, messages.size)
        assertEquals(str(R.string.quota_nothing_to_check).replaceFirstChar { it.uppercase() }, messages.single())
    }

    // ---- starting the benchmark -----------------------------------------------------------------

    @Test fun `with no kept recording the benchmark says there is no audio`() {
        vm.startBenchmark()
        await("no audio") { vm.bench.value == BenchmarkState.NoAudio }

        assertFalse(vm.benchmarkActive)
        assertTrue(messages.isEmpty())
    }

    @Test fun `a history entry whose audio file is gone is no audio either`() {
        val e = keepADictation()
        RecordingStore.delete(app, e.recording)

        vm.startBenchmark()
        await("no audio") { vm.bench.value == BenchmarkState.NoAudio }
    }

    @Test fun `a kept recording yields a plan with the audio, the raw text and the keyed providers counted`() {
        groqStt()
        SecurePrefs.putChatApiKey(app, "chat-key", Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.CHAT, listOf(Provider.GROQ))
        keepADictation(text = "Cleaned.", raw = "cleaned um", audio = wav(96_000))

        val confirm = prepared()
        val plan = confirm.plan

        assertEquals(44 + 96_000, plan.wav.size)
        assertEquals("the raw transcript is what cleanup is timed on", "cleaned um", plan.rawText)
        assertEquals(1, plan.sttCount)
        assertEquals(1, plan.chatCount)
        assertEquals(0, plan.localCount)
        assertEquals("nothing is installed on a fresh phone", MODEL_CATALOG, plan.missing)
        assertEquals(SettingsLogic.audioSeconds(plan.wav.size), plan.seconds, 0.0001)
        assertEquals(3.0, plan.seconds, 0.0001)
        assertTrue("preparing and confirming do not count as running the benchmark", !vm.benchmarkActive)
    }

    @Test fun `an uncleaned entry is benchmarked on its text, and providers without a key are not counted`() {
        keepADictation(text = "plain words", raw = "")

        val plan = prepared().plan

        assertEquals("plain words", plan.rawText)
        assertEquals(0, plan.sttCount)
        assertEquals(0, plan.chatCount)
    }

    // ---- prompts --------------------------------------------------------------------------------

    @Test fun `dismissing a prompt closes it only while it is still showing`() {
        keepADictation()
        val confirm = prepared()

        vm.dismissPrompt(BenchmarkState.Confirm(plan()))
        assertSame("a stale prompt does not close the current one", confirm, vm.bench.value)

        vm.dismissPrompt(confirm)
        assertEquals(BenchmarkState.Idle, vm.bench.value)
    }

    @Test fun `confirming with models still missing offers to install them first`() {
        val p = plan(missing = listOf(MODEL_CATALOG.first()))

        vm.confirmRun(p)

        assertEquals(BenchmarkState.OfferInstall(p), vm.bench.value)
        assertTrue("nothing runs before the user decides", sttCalls.isEmpty())
    }

    // ---- running --------------------------------------------------------------------------------

    @Test fun `confirming with nothing missing runs the benchmark and publishes the report`() {
        groqStt()
        val p = plan()

        vm.confirmRun(p)
        assertTrue(vm.bench.value is BenchmarkState.Running)
        await("report") { vm.report.value != null }

        assertEquals(BenchmarkState.Idle, vm.bench.value)
        val report = vm.report.value!!
        assertEquals(listOf("Groq"), report.samples.map { it.provider })
        assertTrue(report.samples.single().ok)
        assertEquals(2000, report.audioMs)
        assertTrue("the run is logged", LogStore.lines(app).any { it.endsWith("Benchmark finished: 1/1 ok") })
        Thread.sleep(200)
        assertTrue("a finished run needs no snackbar", messages.isEmpty())
    }

    @Test fun `skipping the install runs on what is already there`() {
        groqStt()

        vm.skipInstall(plan(missing = MODEL_CATALOG))
        await("report") { vm.report.value != null }

        assertEquals(1, vm.report.value!!.samples.size)
        assertTrue("nothing was downloaded", downloadCalls.isEmpty())
    }

    @Test fun `a report can be cleared`() {
        groqStt()
        vm.confirmRun(plan())
        await("report") { vm.report.value != null }

        vm.clearReport()

        assertNull(vm.report.value)
    }

    @Test fun `starting again while the benchmark runs is refused with a message and changes nothing`() {
        groqStt()
        keepADictation()
        sttGate = CountDownLatch(1)
        vm.confirmRun(plan())
        await("request in flight") { sttCalls.isNotEmpty() }
        assertTrue(vm.benchmarkActive)
        val running = vm.bench.value

        vm.startBenchmark()
        await("refusal message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.benchmark_already_running)), messages.toList())
        assertSame(running, vm.bench.value)
        sttGate!!.countDown()
        await("finished") { vm.report.value != null }
    }

    @Test fun `cancelling a run shows the cancelling state, keeps what finished and says so`() {
        groqStt()
        SecurePrefs.putSttApiKey(app, "mistral-key", Provider.MISTRAL)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ, Provider.MISTRAL))
        sttGate = CountDownLatch(1)
        vm.confirmRun(plan())
        await("first request in flight") { sttCalls.size == 1 }

        vm.cancelBenchmark()
        assertTrue((vm.bench.value as BenchmarkState.Running).cancelling)
        sttGate!!.countDown()
        await("finished") { vm.report.value != null }
        await("cancel message") { messages.isNotEmpty() }

        assertEquals(BenchmarkState.Idle, vm.bench.value)
        assertEquals("the request in flight finished, the second provider was never asked", listOf("Groq"), vm.report.value!!.samples.map { it.provider })
        assertEquals(1, sttCalls.size)
        assertEquals(listOf(str(R.string.benchmark_cancelled)), messages.toList())
    }

    @Test fun `cancelling with nothing running changes nothing`() {
        vm.cancelBenchmark()

        assertEquals(BenchmarkState.Idle, vm.bench.value)
    }

    // ---- installing models first ----------------------------------------------------------------

    @Test fun `a failed model install is reported and the benchmark still runs on what exists`() {
        groqStt()
        val model = MODEL_CATALOG.first()

        vm.installThenRun(plan(missing = listOf(model)))
        await("report") { vm.report.value != null }
        await("install failure message") { messages.isNotEmpty() }

        assertEquals(1, downloadCalls.size)
        assertTrue(downloadCalls.single(), downloadCalls.single().startsWith("https://"))
        val note = messages.single()
        assertTrue(note, note.startsWith("1 model failed to install: ${model.name}: "))
        assertTrue("the error names the HTTP status", note.contains("404"))
        assertEquals(BenchmarkState.Idle, vm.bench.value)
        assertEquals(1, vm.report.value!!.samples.size)
        assertTrue(LogStore.lines(app).any { it.contains("Model install failed: ${model.name}") })
    }

    @Test fun `several failed installs are counted in one message`() {
        groqStt()

        vm.installThenRun(plan(missing = MODEL_CATALOG.take(2)))
        await("report") { vm.report.value != null }
        await("install failure message") { messages.isNotEmpty() }

        assertEquals(2, downloadCalls.size)
        assertTrue(messages.single(), messages.single().startsWith("2 models failed to install: "))
    }

    @Test fun `cancelling during the install stops after the current model and runs nothing`() {
        groqStt()
        downloadGate = CountDownLatch(1)
        val first = MODEL_CATALOG[0]
        val second = MODEL_CATALOG[1]

        vm.installThenRun(plan(missing = listOf(first, second)))
        await("first download started") { downloadCalls.isNotEmpty() }
        val installing = vm.bench.value as BenchmarkState.Installing
        assertEquals(0, installing.done)
        assertEquals(2, installing.total)
        assertTrue(vm.benchmarkActive)

        vm.cancelBenchmark()
        assertTrue((vm.bench.value as BenchmarkState.Installing).cancelling)
        downloadGate!!.countDown()
        await("idle") { vm.bench.value == BenchmarkState.Idle }

        assertEquals("the second model was never fetched", 1, downloadCalls.size)
        assertTrue("a cancelled install does not start the benchmark", sttCalls.isEmpty())
        assertNull(vm.report.value)
        assertNotNull(messages.singleOrNull())
        assertTrue(messages.single().startsWith("1 model failed to install: "))
    }
}

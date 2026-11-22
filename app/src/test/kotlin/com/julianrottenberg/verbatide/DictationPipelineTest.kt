package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val testStrings = NameStrings

/** Everything runs on the calling thread; delayed tasks wait until the test fires them. */
private class InlineThreads : DictationThreads {
    val timer = FakeTimer()

    override fun background(
        name: String,
        task: () -> Unit,
    ) = task()

    override fun post(task: () -> Unit) = task()

    override fun postDelayed(
        delayMs: Long,
        task: () -> Unit,
    ) = timer.schedule(delayMs, task)
}

private class FakeLocal : LocalStt {
    var ready = true
    var text: String? = "hello world"
    var failure: Exception? = null
    var onLoad: () -> Unit = {}
    var onDecode: () -> Unit = {}
    var decodes = 0

    override fun ensureLoaded(): Boolean {
        onLoad()
        return ready
    }

    override fun modelName() = "whisper-test"

    override fun transcribe(
        pcm: ByteArray,
        stillWanted: () -> Boolean,
    ): String? {
        decodes++
        onDecode()
        failure?.let { throw it }
        return text
    }
}

/** Target type is the package name, so tests can see which field text went to. */
private class FakeField : FieldWriter<String> {
    var outcome = TextInjector.Outcome.INSERTED
    var canDelete = true
    var onInsert: () -> Unit = {}
    val inserts = mutableListOf<Pair<String?, String>>()
    var deletes = 0

    override fun insert(
        target: String?,
        text: String,
        keepOnClipboard: Boolean,
    ): TextInjector.Outcome {
        inserts += target to text
        onInsert()
        return outcome
    }

    override fun deleteLast(): Boolean {
        deletes++
        return canDelete
    }

    override fun packageOf(target: String) = target

    override fun isPassword(target: String) = target.startsWith("password:")
}

/** Ids are "rec-1", "rec-2", … in save order. */
private class FakeRecording : RecordingSink {
    var keep = true
    override var id: String? = null
    private var count = 0
    val saved = mutableListOf<String>()
    val discarded = mutableListOf<String>()
    val recorded = mutableListOf<HistoryEntry>()

    override fun wanted() = keep

    private var owner = Long.MIN_VALUE

    override fun save(
        pcm: ByteArray,
        owner: Long,
    ) {
        if (!keep) return
        val newId = "rec-${++count}"
        saved += newId
        if (this.owner > owner) {
            discarded += newId
            return
        }
        id?.let { discarded += it }
        id = newId
        this.owner = owner
    }

    /** What [keepForRetry] answers: false stands for no encrypted storage, or History off. */
    var canKeepForRetry = true
    val keptForRetry = mutableListOf<String>()

    override fun keepForRetry(
        pcm: ByteArray,
        owner: Long,
    ): Boolean {
        if (!canKeepForRetry || this.owner > owner) return false
        val newId = "retry-${++count}"
        keptForRetry += newId
        id = newId
        this.owner = owner
        return true
    }

    override fun discard(owner: Long?) {
        if (owner != null && owner != this.owner) return
        val old = id ?: return
        id = null
        this.owner = Long.MIN_VALUE
        discarded += old
    }

    override fun entry(
        text: String,
        provider: String,
        model: String,
        languageHint: String?,
        fallbackDepth: Int,
        sttMs: Long,
    ) = HistoryEntry(
        ts = 0,
        text = text,
        provider = provider,
        lang = languageHint,
        model = model,
        fallbackDepth = fallbackDepth,
        sttMs = sttMs,
        recording = id.orEmpty(),
    )

    var epoch = 0L
    val recordedEpochs = mutableListOf<Long>()

    override fun historyEpoch() = epoch

    override fun record(
        e: HistoryEntry,
        epoch: Long,
        owner: Long,
    ) {
        // Same rule as PendingRecording: only the owner's audio goes with the entry.
        if (owner != this.owner) {
            recorded += if (e.recording.isNotBlank()) e.copy(recording = "", durMs = 0) else e
            recordedEpochs += epoch
            return
        }
        id = null
        this.owner = Long.MIN_VALUE
        recorded += e
        recordedEpochs += epoch
    }
}

private class FakeLookups : DictationLookups {
    var keys = true
    val tones = mutableMapOf<String, String>()

    override fun hasSttKey(provider: Provider) = keys

    override fun hasChatKey(provider: Provider) = keys

    override fun outputTerms() = emptyList<String>()

    override fun toneInstruction(packageName: String?) = tones[packageName].orEmpty()
}

private class FakeUi : DictationUi {
    val progress = mutableListOf<String>()
    val finished = mutableListOf<Pair<String?, Long>>()

    override fun progress(text: String) {
        progress += text
    }

    override fun finished(
        message: String?,
        durationMs: Long,
    ) {
        finished += message to durationMs
    }
}

private class FakeClock : DictationClock {
    var elapsed = 10_000L
    val now = 1_700_000_000_000L

    /** Each reading is 400 ms after the previous one, so a decode "takes" 400 ms. */
    override fun elapsedMs() = elapsed.also { elapsed += 400 }

    override fun nowMs() = now
}

private class FakeLog : DictationLog {
    val diag = mutableListOf<String>()

    override fun diag(message: String) {
        diag += message
    }

    override fun trace(message: String) = Unit

    override fun error(
        message: String,
        error: Throwable,
    ) = Unit
}

/**
 * Drives [DictationPipeline] the way the service does (invalidate when a
 * recording starts, start when it stops) with every seam faked. Threads run
 * inline, so each test is synchronous; cloud providers answer only when the
 * test makes them.
 */
class DictationPipelineTest {
    private val prefs = FakePrefs()
    private val processor = TranscriptProcessor(testStrings) { it }
    private val local = FakeLocal()
    private val stt = ManualStt()
    private val chat = ManualStt()
    private val health = FakeHealth()
    private val field = FakeField()
    private val recording = FakeRecording()
    private val lookups = FakeLookups()
    private val ui = FakeUi()
    private val threads = InlineThreads()
    private val clock = FakeClock()
    private val log = FakeLog()

    private val pipeline =
        DictationPipeline(prefs, processor, local, stt, chat, health, field, recording, lookups, ui, testStrings, threads, clock, log)

    // One second of a 440 Hz tone at about -12 dBFS: audible, so it passes
    // the silence gate like speech would.
    private val oneSecond = tone(seconds = 1)

    private fun tone(seconds: Int): ByteArray {
        val n = AudioCapture.SAMPLE_RATE * seconds
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (8000 * kotlin.math.sin(2 * Math.PI * 440 * i / AudioCapture.SAMPLE_RATE)).toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = (v shr 8).toByte()
        }
        return out
    }
    private val notes = "com.example.notes"

    private fun dictate(
        target: String? = notes,
        notice: String? = null,
        pcm: ByteArray = oneSecond,
    ) {
        pipeline.invalidate()
        pipeline.start({ target }, notice) { pcm }
    }

    private fun setPref(
        key: String,
        value: Boolean,
    ) = prefs.edit().putBoolean(key, value).apply()

    private fun useCloud(chain: List<Provider> = listOf(Provider.MISTRAL)) {
        setPref("use_local", false)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, chain)
    }

    private fun useCleanup(chain: List<Provider> = listOf(Provider.MISTRAL)) {
        setPref("use_post_processing", true)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.CHAT, chain)
    }

    private fun answer(
        transport: ManualStt,
        index: Int,
        text: String?,
        error: String? = null,
    ) = transport.calls[index].onResult(Reply(text, error))

    private fun assertNothingDelivered() {
        assertTrue(field.inserts.isEmpty())
        assertTrue(recording.recorded.isEmpty())
        assertTrue(ui.finished.isEmpty())
    }

    // --- cancellation ------------------------------------------------------

    @Test fun `cancel during an on-device decode drops the late result and its audio`() {
        local.onDecode = { pipeline.cancel() }
        dictate()
        assertEquals(1, local.decodes)
        assertNothingDelivered()
        assertEquals(listOf("rec-1"), recording.saved)
        assertEquals(listOf("rec-1"), recording.discarded)
    }

    @Test fun `cancel during cloud transcription drops the late answer and its audio`() {
        useCloud()
        dictate()
        assertEquals(1, stt.calls.size)
        pipeline.cancel()
        assertTrue(stt.calls[0].cancelled)
        answer(stt, 0, "late text")
        assertNothingDelivered()
        assertEquals(listOf("rec-1"), recording.discarded)
        assertTrue(health.ok.isEmpty())
    }

    @Test fun `cancel during cleanup drops the cleaned text`() {
        useCleanup()
        dictate()
        assertEquals(1, chat.calls.size)
        pipeline.cancel()
        assertTrue(chat.calls[0].cancelled)
        answer(chat, 0, "Hello world.")
        assertNothingDelivered()
        assertEquals(listOf("rec-1"), recording.discarded)
    }

    // --- on-device model missing -------------------------------------------

    @Test fun `missing on-device model fails closed when the cloud fallback is off`() {
        local.ready = false
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.MISTRAL))
        dictate()
        assertTrue(stt.calls.isEmpty())
        assertEquals(0, local.decodes)
        assertEquals(listOf("service_local_missing" to 6000L), ui.finished)
        assertTrue(recording.saved.isEmpty())
        assertTrue(field.inserts.isEmpty())
    }

    @Test fun `missing on-device model uses the cloud chain when the fallback is on`() {
        local.ready = false
        setPref(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, true)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.MISTRAL))
        dictate()
        assertEquals(listOf(Provider.MISTRAL), stt.providers())
        assertTrue(ui.progress.toString(), "service_local_fallback(Mistral)" in ui.progress)
        answer(stt, 0, "hello from the cloud")
        assertEquals(listOf(notes to "hello from the cloud"), field.inserts)
        val entry = recording.recorded.single()
        assertEquals("mistral", entry.provider)
        assertEquals("rec-1", entry.recording)
        assertEquals(listOf("service_local_fallback_note(Mistral)" to 5000L), ui.finished)
    }

    @Test fun `the cloud fallback note survives cleanup`() {
        local.ready = false
        setPref(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, true)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.MISTRAL))
        useCleanup()
        dictate()
        answer(stt, 0, "so the meeting is at three")
        answer(chat, 0, "So the meeting is at three.")
        assertEquals(listOf(notes to "So the meeting is at three."), field.inserts)
        assertEquals(listOf("service_local_fallback_note(Mistral)" to 5000L), ui.finished)
    }

    // --- voice commands and silence ------------------------------------------

    @Test fun `silent transcript gets no history entry and drops its audio`() {
        local.text = "  "
        dictate()
        assertTrue(field.inserts.isEmpty())
        assertTrue(recording.recorded.isEmpty())
        assertEquals(listOf("rec-1"), recording.discarded)
        assertEquals(listOf("service_no_speech" to 3500L), ui.finished)
    }

    @Test fun `delete that removes the last insertion and drops its audio`() {
        local.text = "Delete that."
        dictate()
        assertEquals(1, field.deletes)
        assertTrue(field.inserts.isEmpty())
        assertTrue(recording.recorded.isEmpty())
        assertEquals(listOf("rec-1"), recording.discarded)
        assertEquals(listOf("service_deleted_last_in_history" to 2500L), ui.finished)
    }

    @Test fun `delete that with nothing to delete says so`() {
        local.text = "delete that"
        field.canDelete = false
        dictate()
        assertEquals(listOf("service_nothing_to_delete" to 2500L), ui.finished)
    }

    @Test fun `a bare break command inserts the break without a history entry`() {
        local.text = "New paragraph."
        dictate()
        assertEquals(listOf(notes to "\n\n"), field.inserts)
        assertTrue(recording.recorded.isEmpty())
        assertEquals(listOf("rec-1"), recording.discarded)
        assertEquals(listOf("service_inserted" to 1200L), ui.finished)
    }

    // --- normal dictation ----------------------------------------------------

    @Test fun `a dictation is inserted once and recorded once with its audio`() {
        dictate()
        assertEquals(listOf(notes to "hello world"), field.inserts)
        val entry = recording.recorded.single()
        assertEquals("hello world", entry.text)
        assertEquals("on-device", entry.provider)
        assertEquals("whisper-test", entry.model)
        assertEquals("rec-1", entry.recording)
        assertEquals(400L, entry.sttMs)
        assertEquals(clock.now, entry.ts)
        assertEquals("", entry.failure)
        assertTrue(recording.discarded.isEmpty())
        assertEquals(listOf("service_inserted" to 1200L), ui.finished)
    }

    @Test fun `a decode that fails after a newer dictation began leaves that dictation's audio alone`() {
        local.onDecode = {
            // A newer dictation takes over and keeps its audio...
            pipeline.invalidate()
            recording.save(ByteArray(8), Long.MAX_VALUE)
        }
        // ...and only then does the old decode fail.
        local.failure = IllegalStateException("decoder crashed")
        dictate()
        assertTrue("no failure entry for a dictation that was replaced", recording.recorded.isEmpty())
        assertEquals("the newer dictation still owns its recording", "rec-2", recording.id)
        assertTrue(ui.finished.isEmpty())
    }

    @Test fun `a newer dictation that starts while text is being inserted keeps its own audio`() {
        field.onInsert = {
            // Between the insert and its history entry, a newer dictation
            // begins and keeps its audio.
            pipeline.invalidate()
            recording.save(ByteArray(8), Long.MAX_VALUE)
        }
        dictate()
        val entry = recording.recorded.single()
        assertEquals("the inserted text still gets its entry", "hello world", entry.text)
        assertEquals("but not the newer dictation's audio", "", entry.recording)
        assertEquals("rec-2", recording.id)
    }

    @Test fun `text refused because the field became a password field is not kept in history`() {
        field.outcome = TextInjector.Outcome.REFUSED
        dictate()
        assertEquals("the insert was attempted", 1, field.inserts.size)
        assertTrue("no history entry", recording.recorded.isEmpty())
        assertEquals("its kept audio is deleted too", listOf("rec-1"), recording.discarded)
        assertEquals(listOf("service_outcome_refused" to 5000L), ui.finished)
    }

    @Test fun `without kept audio the entry has no recording`() {
        recording.keep = false
        dictate()
        assertEquals("", recording.recorded.single().recording)
    }

    @Test fun `a notice from recording is repeated with the result`() {
        dictate(notice = "Stopped at the length limit")
        assertEquals(listOf("Stopped at the length limit" to 5000L), ui.finished)
    }

    @Test fun `a recording under a tenth of a second is not transcribed`() {
        dictate(pcm = ByteArray(100))
        assertEquals(0, local.decodes)
        assertTrue(recording.saved.isEmpty())
        assertEquals(listOf("service_nothing_recorded" to 3500L), ui.finished)
    }

    @Test fun `an on-device error keeps the audio as a failed entry`() {
        local.failure = IllegalStateException("boom")
        dictate()
        assertTrue(field.inserts.isEmpty())
        val entry = recording.recorded.single()
        assertEquals("on-device error: IllegalStateException", entry.failure)
        assertEquals("rec-1", entry.recording)
        assertEquals(listOf("service_local_failed" to 3500L), ui.finished)
    }

    // --- cleanup ---------------------------------------------------------------

    @Test fun `cleanup rejected by the guard inserts the raw text with the guard's message`() {
        val raw = "please send the quarterly report to the finance team tomorrow morning"
        val rewritten = "Our weekend plans include hiking near the lake and a picnic afterwards"
        val expected = processor.accept(raw, rewritten, CleanupLevel.current(prefs), hasTone = false, guardOn = true)
        assertTrue("scenario must trip the guard", expected.verdict is CleanupGuard.Verdict.Reject)

        useCleanup()
        local.text = raw
        dictate()
        assertTrue("service_cleaning" in ui.progress)
        answer(chat, 0, rewritten)
        assertEquals(listOf(notes to raw), field.inserts)
        val entry = recording.recorded.single()
        assertEquals(raw, entry.text)
        assertEquals(false, entry.cleaned)
        assertEquals(expected.failure, entry.failure)
        assertEquals("mistral", entry.cleanupProvider)
        assertEquals(listOf(expected.message to 5000L), ui.finished)
        assertTrue(log.diag.any { it.startsWith("Cleanup Mistral rejected") })
    }

    @Test fun `accepted cleanup inserts the cleaned text and keeps the raw one in history`() {
        val raw = "so the meeting is at three"
        val cleaned = "So the meeting is at three."
        assertTrue(processor.accept(raw, cleaned, CleanupLevel.current(prefs), hasTone = false, guardOn = true).cleaned)

        useCleanup()
        local.text = raw
        dictate()
        answer(chat, 0, cleaned)
        assertEquals(listOf(notes to cleaned), field.inserts)
        val entry = recording.recorded.single()
        assertEquals(cleaned, entry.text)
        assertEquals(raw, entry.rawText)
        assertEquals(true, entry.cleaned)
        assertEquals("rec-1", entry.recording)
        assertEquals(listOf("service_inserted" to 1200L), ui.finished)
    }

    @Test fun `cleanup failing everywhere inserts the transcript as spoken`() {
        val expected = processor.failed("hello world", "HTTP 500 upstream")
        useCleanup()
        dictate()
        answer(chat, 0, null, "HTTP 500 upstream")
        assertEquals(listOf(notes to "hello world"), field.inserts)
        assertEquals(expected.failure, recording.recorded.single().failure)
        assertEquals(listOf(expected.message to 5000L), ui.finished)
    }

    @Test fun `cleanup uses the tone of the app the text goes to`() {
        lookups.tones["com.example.mail"] = "Formal."
        useCleanup()
        dictate(target = "com.example.mail")
        assertEquals("Formal.", chat.calls.single().request?.toneInstruction)
    }

    // --- cloud failures -------------------------------------------------------

    @Test fun `every provider failing records the failure and says why`() {
        useCloud(listOf(Provider.MISTRAL, Provider.MINIMAX))
        dictate()
        answer(stt, 0, null, "HTTP 500 upstream")
        assertEquals(listOf(Provider.MISTRAL, Provider.MINIMAX), stt.providers())
        assertTrue(ui.progress.toString(), "dictation_switch_notice(Mistral,dictation_reason_failed,MiniMax)" in ui.progress)
        answer(stt, 1, null, "HTTP 503 down")

        assertTrue(field.inserts.isEmpty())
        val entry = recording.recorded.single()
        assertEquals("", entry.text)
        assertEquals("minimax", entry.provider)
        assertEquals(1, entry.fallbackDepth)
        assertEquals(SafeError.summary("HTTP 503 down"), entry.failure)
        assertEquals("rec-1", entry.recording)
        assertEquals(listOf("service_transcription_failed(failure_http(503,failure_http_provider))\nservice_retry_in_history" to 5000L), ui.finished)
    }

    @Test fun `a provider that never answers times out`() {
        useCloud()
        dictate()
        threads.timer.fireLast()
        assertTrue(stt.calls[0].cancelled)
        assertEquals(listOf("service_timeout(Mistral,45)\nservice_retry_in_history" to 4000L), ui.finished)
        assertEquals("timeout", recording.recorded.single().failure)
    }

    // --- a failed cloud dictation's audio, with Keep recordings off ------------

    @Test fun `with Keep recordings off, a failed cloud dictation keeps its audio for a retry for a day`() {
        recording.keep = false
        useCloud()
        dictate()
        assertTrue("nothing is written while the upload runs", recording.saved.isEmpty())
        answer(stt, 0, null, "HTTP 503 down")

        val entry = recording.recorded.single()
        assertEquals(listOf("retry-1"), recording.keptForRetry)
        assertEquals("retry-1", entry.recording)
        assertEquals(clock.now + 24 * 3600_000L, entry.audioUntil)
        assertEquals(SafeError.summary("HTTP 503 down"), entry.failure)
        assertEquals(listOf("service_transcription_failed(failure_http(503,failure_http_provider))\nservice_retry_in_history" to 5000L), ui.finished)
    }

    @Test fun `with Keep recordings off, a cloud dictation that works keeps no audio`() {
        recording.keep = false
        useCloud()
        dictate()
        answer(stt, 0, "hello there")

        assertTrue(recording.keptForRetry.isEmpty())
        assertEquals("", recording.recorded.single().recording)
        assertEquals(0L, recording.recorded.single().audioUntil)
    }

    @Test fun `with Keep recordings on, a failed dictation's audio is kept as before, with no expiry`() {
        useCloud()
        dictate()
        answer(stt, 0, null, "HTTP 503 down")

        assertTrue(recording.keptForRetry.isEmpty())
        assertEquals("rec-1", recording.recorded.single().recording)
        assertEquals(0L, recording.recorded.single().audioUntil)
    }

    @Test fun `when the audio cannot be kept for a retry, a failure leaves no entry, as before`() {
        recording.keep = false
        recording.canKeepForRetry = false
        useCloud()
        dictate()
        answer(stt, 0, null, "HTTP 503 down")

        assertTrue(recording.recorded.isEmpty())
        assertEquals(listOf("service_transcription_failed(failure_http(503,failure_http_provider))" to 5000L), ui.finished)
    }

    @Test fun `a dictation cancelled before its failure arrives keeps no audio for a retry`() {
        recording.keep = false
        useCloud()
        dictate()
        pipeline.cancel()
        answer(stt, 0, null, "HTTP 503 down")

        assertTrue(recording.keptForRetry.isEmpty())
        assertTrue(recording.recorded.isEmpty())
    }

    @Test fun `no provider with a key sends nothing`() {
        lookups.keys = false
        useCloud(listOf(Provider.MISTRAL, Provider.MINIMAX))
        dictate()
        assertTrue(stt.calls.isEmpty())
        assertTrue(recording.saved.isEmpty())
        assertEquals(listOf("service_no_key_multi" to 5000L), ui.finished)
    }

    // --- insertion outcomes ----------------------------------------------------

    private fun assertOutcomeMessage(
        outcome: TextInjector.Outcome,
        message: String,
        durationMs: Long,
    ) {
        field.outcome = outcome
        dictate()
        assertEquals(listOf(message to durationMs), ui.finished)
        // The entry is recorded unless a password field refused the text: also
        // when the text reached neither the field nor the clipboard, so that
        // History still has it.
        assertEquals(if (outcome == TextInjector.Outcome.REFUSED) 0 else 1, recording.recorded.size)
    }

    @Test fun `copied outcome tells the user to paste`() = assertOutcomeMessage(TextInjector.Outcome.COPIED, "service_outcome_copied", 5000)

    @Test fun `no field outcome says so`() = assertOutcomeMessage(TextInjector.Outcome.NO_FIELD, "service_outcome_no_field", 5000)

    @Test fun `text neither inserted nor copied says so`() = assertOutcomeMessage(TextInjector.Outcome.NOT_DELIVERED, "service_outcome_not_delivered", 5000)

    @Test fun `refused outcome says so`() = assertOutcomeMessage(TextInjector.Outcome.REFUSED, "service_outcome_refused", 5000)

    @Test fun `pasted outcome counts as inserted`() = assertOutcomeMessage(TextInjector.Outcome.PASTED, "service_inserted", 1200)

    // --- back to back -----------------------------------------------------------

    @Test fun `back to back dictations each record their own audio`() {
        dictate()
        local.text = "second one"
        dictate(target = "com.example.chat")
        assertEquals(listOf(notes to "hello world", "com.example.chat" to "second one"), field.inserts)
        assertEquals(listOf("rec-1", "rec-2"), recording.recorded.map { it.recording })
    }

    @Test fun `a superseded dictation's audio never reaches the next one`() {
        // Cancelled while the model was still loading: the cloud fallback
        // saves the audio before it notices, and the handle is left behind.
        local.ready = false
        setPref(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, true)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.MISTRAL))
        local.onLoad = { pipeline.cancel() }
        dictate()
        assertTrue(stt.calls.isEmpty())
        // The fallback notices the cancel right after saving and drops its own audio.
        assertEquals(listOf("rec-1"), recording.discarded)
        assertNull(recording.id)

        local.ready = true
        local.onLoad = {}
        dictate()
        assertEquals(listOf("rec-1"), recording.discarded)
        assertEquals("rec-2", recording.recorded.single().recording)
        assertNull(recording.id)
    }

    @Test fun `a slow old decode that turns stale never deletes the newer dictation's audio`() {
        // Dictation 1 is still decoding when the user records dictation 2,
        // which saves its audio and waits for cleanup. When dictation 1's
        // decode returns it is stale and discards: only its own audio.
        useCleanup()
        local.text = "first"
        var nested = false
        local.onDecode = {
            if (!nested) {
                nested = true
                local.text = "second"
                dictate(target = "com.example.chat")
            }
        }
        dictate()
        assertEquals(listOf("rec-1"), recording.discarded)
        assertEquals("rec-2", recording.id)

        answer(chat, 0, "Second.")
        assertEquals("rec-2", recording.recorded.single().recording)
        assertEquals(listOf("com.example.chat" to "Second."), field.inserts)
    }

    @Test fun `a cancel while the field is being captured still stops the recorder, and nothing else happens`() {
        var stopped = false
        pipeline.invalidate()
        pipeline.start({
            pipeline.cancel()
            notes
        }, null) {
            stopped = true
            oneSecond
        }
        assertTrue("the microphone must be released even for a cancelled dictation", stopped)
        assertTrue(field.inserts.isEmpty())
        assertTrue(recording.recorded.isEmpty())
        assertEquals(0, local.decodes)
    }

    @Test fun `a dictation stopped while a password field has focus is neither transcribed, sent nor copied`() {
        useCloud()
        dictate(target = "password:com.example.bank")
        assertTrue("nothing uploaded", stt.calls.isEmpty())
        assertEquals(0, local.decodes)
        assertTrue("nothing inserted or copied", field.inserts.isEmpty())
        assertTrue(recording.saved.isEmpty())
        assertTrue(recording.recorded.isEmpty())
        assertEquals(listOf("service_password_field" to 4000L), ui.finished)
    }

    @Test fun `a silent recording is neither decoded nor sent to any provider`() {
        setPref(AppPrefs.KEY_USE_LOCAL, false)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.MISTRAL, Provider.GROQ))
        dictate(pcm = ByteArray(AudioCapture.BYTES_PER_SECOND * 2))
        assertTrue("nothing uploaded", stt.calls.isEmpty())
        assertEquals(0, local.decodes)
        assertTrue(field.inserts.isEmpty())
        assertTrue(recording.saved.isEmpty())
        assertEquals(listOf("service_nothing_heard" to 4000L), ui.finished)
    }

    @Test fun `an entry carries the history epoch from when recording stopped, not from delivery`() {
        useCleanup()
        recording.epoch = 7
        dictate()
        // "Delete all history" while cleanup is still running.
        recording.epoch = 8
        answer(chat, 0, "Hello world.")
        assertEquals(listOf(7L), recording.recordedEpochs)
    }

    @Test fun `an insert still running when history is cleared and a new dictation stops keeps its own epoch`() {
        recording.epoch = 7
        field.onInsert = {
            field.onInsert = {}
            // While the first insert is in flight: "Delete all history", then a
            // second dictation stops recording and is delivered.
            recording.epoch = 8
            dictate()
        }
        dictate()
        // The second dictation's entry, then the first one's under the epoch it
        // started with, so a cleared history does not get it back.
        assertEquals(listOf(8L, 7L), recording.recordedEpochs)
    }

    @Test fun `an insert that passed its check before a newer dictation stopped goes to its own field`() {
        // The insert reads "keep on clipboard" between its token check and the
        // insertion: run a whole second dictation, into another app, right there.
        var raced = false
        val racingPrefs =
            object : android.content.SharedPreferences by prefs {
                override fun getBoolean(
                    key: String,
                    defValue: Boolean,
                ): Boolean {
                    if (key == AppPrefs.KEY_KEEP_CLIPBOARD && !raced) {
                        raced = true
                        local.text = "second one"
                        racingPipeline.invalidate()
                        racingPipeline.start({ "com.example.chat" }, null) { oneSecond }
                    }
                    return prefs.getBoolean(key, defValue)
                }
            }
        racingPipeline =
            DictationPipeline(racingPrefs, processor, local, stt, chat, health, field, recording, lookups, ui, testStrings, threads, clock, log)

        racingPipeline.invalidate()
        racingPipeline.start({ notes }, null) { oneSecond }

        // The newer dictation's text in its field, and the first one's in the
        // field it captured, never in the newer one's.
        assertEquals(listOf("com.example.chat" to "second one", notes to "hello world"), field.inserts)
    }

    private lateinit var racingPipeline: DictationPipeline<String>

    @Test fun `a cleanup provider that never answers times out and the words go in as spoken`() {
        useCleanup()
        dictate()
        // The provider never replies; the per-attempt timer fires.
        threads.timer.fireLast()
        assertEquals(listOf(notes to "hello world"), field.inserts)
        assertTrue(chat.calls.single().cancelled)
    }
}

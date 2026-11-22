package com.julianrottenberg.verbatide

import android.content.SharedPreferences

/** Where pipeline work runs. Production: [HandlerDictationThreads]; tests run everything inline. */
interface DictationThreads {
    /** Runs [task] on a new worker thread called [name]. */
    fun background(
        name: String,
        task: () -> Unit,
    )

    /** Runs [task] on the main thread, after whatever is already queued there. */
    fun post(task: () -> Unit)

    /** Runs [task] on the main thread after [delayMs]; cancelling unschedules it. */
    fun postDelayed(
        delayMs: Long,
        task: () -> Unit,
    ): Cancellable
}

/**
 * The text field side of dictation. [insert] and [deleteLast] are IPC into the
 * foreground app and run on a worker thread, so a slow app cannot freeze the
 * bubble. Production: [TextInjector].
 */
interface FieldWriter<F> {
    fun insert(
        target: F?,
        text: String,
        keepOnClipboard: Boolean,
    ): TextInjector.Outcome

    fun deleteLast(): Boolean

    fun packageOf(target: F): String

    /** True when [target] is a password field: the dictation is dropped, not transcribed. */
    fun isPassword(target: F): Boolean = false
}

/** The on-device recognizer. Blocking: worker threads only. Production: [EngineLocalStt]. */
interface LocalStt {
    /** True when a model is loaded, loading an installed one first (or waiting for a load in progress). */
    fun ensureLoaded(): Boolean

    /** The model a decode uses, for history. */
    fun modelName(): String

    /** Null when no model is loaded at decode time, or when [stillWanted] turned false. */
    fun transcribe(
        pcm: ByteArray,
        stillWanted: () -> Boolean,
    ): String?
}

/** The audio kept for the dictation in flight and the history entry that takes it over. Production: [PendingRecording]. */
interface RecordingSink {
    val id: String?

    fun wanted(): Boolean

    /** Keeps [pcm] (16 kHz mono 16-bit, no header) for dictation [owner] (its attempt token); the WAV header is added as it is written. */
    fun save(
        pcm: ByteArray,
        owner: Long,
    )

    /**
     * Keeps [pcm] of dictation [owner], whose transcription failed, so it can
     * be retried from History although the user keeps no recordings. Only
     * where it can be stored encrypted and History is on. True when kept.
     */
    fun keepForRetry(
        pcm: ByteArray,
        owner: Long,
    ): Boolean

    /** Deletes the kept audio; with [owner], only if it belongs to that dictation. */
    fun discard(owner: Long? = null)

    fun entry(
        text: String,
        provider: String,
        model: String,
        languageHint: String?,
        fallbackDepth: Int,
        sttMs: Long,
    ): HistoryEntry

    /** The history's epoch now ([HistoryManager.epoch]); a dictation notes it when it starts. */
    fun historyEpoch(): Long

    /**
     * Writes [e] to history unless the history was cleared since [epoch], and
     * hands it the kept audio of dictation [owner] (deleted if [e] is not
     * written). When a newer dictation has the audio by now, [e] is written
     * without it: the handle is the newer one's.
     */
    fun record(
        e: HistoryEntry,
        epoch: Long,
        owner: Long,
    )
}

/** The user's setup beyond plain settings. Production: [ContextDictationLookups]. */
interface DictationLookups {
    fun hasSttKey(provider: Provider): Boolean

    fun hasChatKey(provider: Provider): Boolean

    /** The dictionary's output spellings. Reads a file: worker threads only. */
    fun outputTerms(): List<String>

    /** The cleanup tone for the app the text goes to. */
    fun toneInstruction(packageName: String?): String
}

/** What the user sees of a dictation. The service implements it. */
interface DictationUi {
    /** A status line while working (a provider switch, "Cleaning up…"). Any thread. */
    fun progress(text: String)

    /** Main thread: the dictation is over. Go idle and show [message] for [durationMs], or hide the message when null. */
    fun finished(
        message: String?,
        durationMs: Long,
    )
}

/** `Context.getString`. */
fun interface UiStrings {
    fun get(
        id: Int,
        vararg args: Any,
    ): String
}

interface DictationClock {
    /** Monotonic, for durations. */
    fun elapsedMs(): Long

    /** Wall clock, for history timestamps. */
    fun nowMs(): Long
}

interface DictationLog {
    /** The diagnostic log the user can export ([LogStore]): status codes and fixed descriptions only. */
    fun diag(message: String)

    /** Logcat only. */
    fun trace(message: String)

    fun error(
        message: String,
        error: Throwable,
    )
}

/**
 * One dictation from "recording stopped" to "text delivered or failed":
 * on-device or cloud transcription, dictionary and voice commands, cleanup
 * and its guard, insertion into the captured field, history.
 *
 * Every Android dependency comes in through the interfaces above, so tests
 * drive it synchronously on the JVM.
 *
 * Threading: [start], [invalidate] and [cancel] are called on the main thread.
 * Blocking work (stopping the recorder, decoding, the cleanup guard, history
 * writes) goes to [DictationThreads.background]; chain replies, insertion and
 * the final message go to [DictationThreads.post].
 */
class DictationPipeline<F>(
    private val prefs: SharedPreferences,
    private val processor: TranscriptProcessor,
    private val local: LocalStt,
    private val sttTransport: SttTransport,
    private val chatTransport: ChatTransport,
    private val health: HealthStore,
    private val field: FieldWriter<F>,
    private val recording: RecordingSink,
    private val lookups: DictationLookups,
    private val ui: DictationUi,
    private val strings: UiStrings,
    private val threads: DictationThreads,
    private val clock: DictationClock,
    private val log: DictationLog,
) {
    /**
     * Bumped by every new dictation and by cancellation. Each pipeline stage
     * receives the token it started with and drops itself when it no longer
     * matches, so a late response from a cancelled attempt never inserts text.
     * The token is passed down explicitly: re-reading it at each fallback hop
     * would let a hop that starts after a cancel adopt the new value.
     */
    @Volatile private var attemptToken = 0L

    /** This dictation's running STT or cleanup chain; cancelling it never touches a benchmark's or redo's calls. */
    @Volatile private var chainRun: Cancellable? = null

    /**
     * What one dictation captured when its recording stopped:
     *  - [epoch]: [RecordingSink.historyEpoch] at that moment;
     *  - [notice]: something the user must hear beyond the result (it was cut
     *    at the length limit, the mic failed), repeated with the result;
     *  - [target]: the field captured then, the only place its text may go.
     */
    private class Attempt<F>(
        val epoch: Long,
        val notice: String?,
    ) {
        @Volatile var target: F? = null
    }

    /**
     * The recent dictations by token. Kept per dictation, not in shared
     * fields: an insert can still be running when a newer dictation stops and
     * captures another field, and it must use its own field, notice and epoch.
     * Guarded by itself.
     */
    private val attempts =
        object : LinkedHashMap<Long, Attempt<F>>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Attempt<F>>?) = size > 4
        }

    private fun attempt(token: Long): Attempt<F>? = synchronized(attempts) { attempts[token] }

    /** The epoch dictation [token] started with; one no history matches if it is long gone, so its entry is dropped. */
    private fun epochOf(token: Long): Long = attempt(token)?.epoch ?: -1L

    /** The field dictation [token] captured, or null (copied to the clipboard instead) once it was cancelled. */
    private fun targetOf(token: Long): F? = attempt(token)?.target

    /** Makes every stage in flight stale. The service calls it when a recording starts or is discarded. */
    fun invalidate() {
        attemptToken++
    }

    /** Stops this dictation wherever it is: no text, no history entry, no kept audio. */
    fun cancel() {
        // Invalidate every in-flight callback, then abort this pipeline's own
        // transports (a benchmark or redo run holds its own).
        val cancelled = attemptToken
        attemptToken++
        chainRun?.cancel()
        chainRun = null
        attempt(cancelled)?.target = null
        // A cancelled dictation gets no history entry, so its kept audio
        // would be an orphan nobody can see or delete.
        recording.discard()
    }

    /**
     * Recording stopped. [captureTarget] finds the field the result goes to;
     * [notice] is repeated with the result. [stopAudio] stops the recorder and
     * returns its PCM. Both block (the capture is IPC into the foreground
     * app), so they run on a worker thread, the capture first: the field is
     * the one focused when the user stopped, not seconds later.
     */
    fun start(
        captureTarget: () -> F?,
        notice: String?,
        stopAudio: () -> ByteArray,
    ) {
        val token = attemptToken
        val attempt = Attempt<F>(recording.historyEpoch(), notice)
        synchronized(attempts) { attempts[token] = attempt }
        // Any handle still held belongs to a dictation that was superseded
        // before it reached history; it must not leak into this one.
        recording.discard()
        threads.background("verbatide-stop") {
            val target = captureTarget()
            // The recorder is stopped whatever happens next: a cancelled
            // dictation must not leave the microphone open.
            val pcm = stopAudio()
            if (token != attemptToken) return@background
            // Started from the tile or shortcut while a password field had
            // focus: the audio is not transcribed or sent anywhere, and no
            // text can end up on the clipboard.
            if (target != null && field.isPassword(target)) {
                log.diag("A password field had focus; nothing transcribed or sent")
                finish(token, strings.get(R.string.service_password_field), 4000)
                return@background
            }
            attempt.target = target
            if (pcm.size < SAMPLE_RATE / 5) { // under 0.1 s
                finish(token, strings.get(R.string.service_nothing_recorded))
                return@background
            }
            // Silence goes nowhere: not to the on-device model, and above all
            // not to every cloud provider in the chain in turn.
            if (!AudioCapture.hasSound(pcm)) {
                log.diag("Recording had no sound; nothing transcribed or sent")
                finish(token, strings.get(R.string.service_nothing_heard), 4000)
                return@background
            }
            val useLocal = prefs.getBoolean(AppPrefs.KEY_USE_LOCAL, true)
            if (useLocal) transcribeLocal(pcm, token) else transcribeApi(pcm, token, fromLocalFallback = false)
        }
    }

    /** Returns to idle with a message, if [token] is still the live dictation. */
    private fun finish(
        token: Long,
        message: String?,
        durationMs: Long = 3500,
    ) {
        threads.post {
            if (token != attemptToken) return@post
            attempt(token)?.target = null
            ui.finished(message, durationMs)
        }
    }

    /**
     * On-device transcription. Fails closed: when the model is missing or still
     * loading, audio is NOT sent to the cloud unless the user explicitly turned
     * on the cloud fallback, and then the result says so.
     */
    private fun transcribeLocal(
        pcm: ByteArray,
        token: Long,
    ) {
        // Waits for a load that is still running at service start.
        if (!local.ensureLoaded()) {
            if (prefs.getBoolean(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, false)) {
                log.diag("On-device model not ready; cloud fallback is on")
                transcribeApi(pcm, token, fromLocalFallback = true)
            } else {
                log.diag("On-device model not ready; nothing sent")
                finish(token, strings.get(R.string.service_local_missing), 6000)
            }
            return
        }
        // Keep audio for local dictations too, when the user opted in.
        if (recording.wanted()) recording.save(pcm, token)
        if (token != attemptToken) {
            recording.discard(token)
            return
        }
        val localModel = local.modelName()
        try {
            val t0 = clock.elapsedMs()
            val text = local.transcribe(pcm) { token == attemptToken }
            if (token != attemptToken) {
                recording.discard(token)
                return
            }
            if (text == null) {
                recordLocalFailure(localModel, "on-device model unloaded", token)
                finish(token, strings.get(R.string.service_local_unloaded))
                return
            }
            val ms = clock.elapsedMs() - t0
            log.trace("Local transcription: ${ms}ms, ${pcm.size / AudioCapture.BYTES_PER_SECOND}s audio")
            if (token != attemptToken) return
            handleTranscription(
                rawText = text,
                provider = "on-device",
                model = localModel,
                sttMs = ms,
                token = token,
            )
        } catch (e: Exception) {
            log.error("Local transcription failed", e)
            log.diag("On-device transcription failed: ${e.javaClass.simpleName}")
            // A decode that failed after this dictation was cancelled or
            // replaced must not record against the recording the new one owns.
            if (token != attemptToken) {
                recording.discard(token)
                return
            }
            recordLocalFailure(localModel, "on-device error: ${e.javaClass.simpleName}", token)
            // The exception text is English and technical; it is in the log.
            finish(token, strings.get(R.string.service_local_failed))
        }
    }

    /** Like a failed cloud attempt: kept audio becomes a retryable history entry instead of an orphan. */
    private fun recordLocalFailure(
        model: String,
        failure: String,
        token: Long,
    ) {
        if (recording.id == null) return
        recording.record(recording.entry("", "on-device", model, null, 0, 0).copy(failure = failure), epochOf(token), token)
    }

    /** Worker thread. */
    private fun transcribeApi(
        pcm: ByteArray,
        token: Long,
        fromLocalFallback: Boolean,
    ) {
        // The upload body writes the WAV header and then these bytes; there is
        // no joined copy of the recording (25 MB at the longest).
        val audio = WavAudio.fromPcm(pcm)
        // Chain order, minus providers the usage check already knows are dry,
        // minus anything without a key or (Custom) without a URL.
        val usable = ProviderChain.usable(prefs, ProviderConfig.Purpose.STT, lookups::hasSttKey)
        if (usable.isEmpty()) {
            val chain = ProviderConfig.chain(prefs, ProviderConfig.Purpose.STT)
            finish(
                token,
                if (chain.size > 1) {
                    strings.get(R.string.service_no_key_multi)
                } else {
                    strings.get(R.string.service_no_key_single)
                },
                5000,
            )
            return
        }
        if (fromLocalFallback) ui.progress(strings.get(R.string.service_local_fallback, usable.first().displayName))
        // Keep the audio once, before the first request, so a failed dictation
        // can be retried from history.
        recording.save(pcm, token)
        if (token != attemptToken) {
            recording.discard(token)
            return
        }
        val language = prefs.getString(AppPrefs.KEY_STT_LANGUAGE, "auto")
        val vocabulary = lookups.outputTerms()
        threads.post { startStt(audio, pcm, usable, language, vocabulary, token, fromLocalFallback) }
    }

    /** Main thread. The chain tries [usable] in order: the whole backup-provider rule lives in [ProviderChain]. */
    private fun startStt(
        audio: WavAudio,
        pcm: ByteArray,
        usable: List<Provider>,
        language: String?,
        vocabulary: List<String>,
        token: Long,
        fromLocalFallback: Boolean,
    ) {
        if (token != attemptToken) return
        val budget = TranscriberClient.budgetMs(audio)
        chainRun =
            newChain(ProviderConfig.Purpose.STT, usable, token, "STT", logAccepted = true, budget + 5_000L) { ProviderConfig.sttModelFor(prefs, it) }
                .runStt(sttTransport, audio, language, vocabulary) { o ->
                    when (o) {
                        is ChainOutcome.Accepted -> {
                            val hint = TranscriptProcessor.languageHint(prefs.getString(AppPrefs.KEY_STT_LANGUAGE, "auto") ?: "auto", o.language)
                            val note = if (fromLocalFallback) strings.get(R.string.service_local_fallback_note, o.provider.displayName) else null
                            threads.background("verbatide-result") {
                                handleTranscription(o.text, hint, o.provider.name.lowercase(), ProviderConfig.sttModelFor(prefs, o.provider), o.index, o.ms, token, note)
                            }
                        }
                        is ChainOutcome.Failed -> sttFailed(o, ProviderConfig.sttModelFor(prefs, o.provider), budget, pcm, token)
                    }
                }
    }

    /** Main thread: the last provider failed. [pcm] is this dictation's audio. */
    private fun sttFailed(
        o: ChainOutcome.Failed,
        model: String,
        budgetMs: Long,
        pcm: ByteArray,
        token: Long,
    ) {
        val summary = SafeError.summary(o.error)
        // Failed dictations still get an entry when the audio was kept, so
        // the user can retry the recording from history. With Keep recordings
        // off the audio is written only now, after the failure, and only for
        // RETRY_AUDIO_MS: a dictation that works never puts audio on disk.
        // Disk work and entry() (it checks the file): off the main thread.
        val message =
            when {
                o.timedOut -> strings.get(R.string.service_timeout, o.provider.displayName, budgetMs / 1000)
                o.error == null -> strings.get(R.string.service_no_speech)
                // The provider's own wording (English, often technical, and it
                // can echo request details) is neither shown nor logged: the
                // log keeps the status and a fixed reason (SafeError.summary),
                // and the user gets that reason in their language.
                else -> strings.get(R.string.service_transcription_failed, FailureText.describe(SafeError.summary(o.error), strings))
            }
        val duration = if (o.timedOut) 4000L else 5000L
        threads.background("verbatide-history") {
            // A cancel since the last reply: no entry, and finish() drops the message.
            if (token != attemptToken) return@background
            val until = if (recording.id == null && recording.keepForRetry(pcm, token)) clock.nowMs() + RETRY_AUDIO_MS else 0L
            if (recording.id == null) {
                finish(token, message, duration)
                return@background
            }
            val entry = recording.entry("", o.provider.name.lowercase(), model, null, o.index, o.ms)
            recording.record(entry.copy(failure = summary, audioUntil = until), epochOf(token), token)
            // Without this nobody knows the recording is waiting there.
            finish(token, withNote(message, strings.get(R.string.service_retry_in_history)), duration)
        }
    }

    /**
     * A chain for this dictation: stale once [token] is gone, replies and timers
     * delivered on the main thread, switches logged and announced.
     */
    private fun newChain(
        purpose: ProviderConfig.Purpose,
        providers: List<Provider>,
        token: Long,
        label: String,
        logAccepted: Boolean,
        timeoutMs: Long = 0,
        detail: (Provider) -> String,
    ) = ProviderChain(
        purpose,
        providers,
        health,
        isCurrent = { token == attemptToken },
        post = threads::post,
        timer = AttemptTimer(threads::postDelayed),
        attemptTimeoutMs = timeoutMs,
        listener =
            DictationListener(
                label,
                detail,
                logAccepted,
                log = log::diag,
                announce = ui::progress,
                switchNotice = { step, error, from, to ->
                    val why =
                        when {
                            step.parkThisProvider -> strings.get(R.string.dictation_reason_unavailable)
                            error == null -> strings.get(R.string.dictation_reason_empty)
                            else -> strings.get(R.string.dictation_reason_failed)
                        }
                    strings.get(R.string.dictation_switch_notice, from, why, to)
                },
            ),
    )

    /** Runs on a worker thread. Dictionary, voice commands, then the cleanup decision. */
    private fun handleTranscription(
        rawText: String?,
        languageHint: String? = null,
        provider: String,
        model: String,
        fallbackDepth: Int = 0,
        sttMs: Long = 0,
        token: Long,
        note: String? = null,
    ) {
        val commandsOn = prefs.getBoolean(VoiceCommands.KEY_ENABLED, VoiceCommands.DEF_ENABLED)
        val prepared =
            processor.prepare(rawText, commandsOn, prefs.getBoolean(AppPrefs.KEY_CLEANUP_ON, false)) {
                ProviderChain.usable(prefs, ProviderConfig.Purpose.CHAT, lookups::hasChatKey)
            }
        when (prepared) {
            TranscriptProcessor.Prepared.Silent -> {
                // Nothing was said: no entry, so no kept recording either.
                recording.discard(token)
                finish(token, strings.get(R.string.service_no_speech))
            }
            TranscriptProcessor.Prepared.DeleteLast -> {
                recording.discard(token)
                threads.background("verbatide-insert") {
                    if (token != attemptToken) return@background
                    val ok = field.deleteLast()
                    finish(
                        token,
                        when {
                            !ok -> strings.get(R.string.service_nothing_to_delete)
                            // The removed text is the previous dictation, which
                            // History still has: say so, it is the only undo.
                            HistoryManager.enabled(prefs) -> strings.get(R.string.service_deleted_last_in_history)
                            else -> strings.get(R.string.service_deleted_last)
                        },
                        2500,
                    )
                }
            }
            is TranscriptProcessor.Prepared.Break -> {
                // A bare "new paragraph" / "new line" is not dictation: insert
                // the break, no history entry, and no kept recording either.
                recording.discard(token)
                deliver(token, prepared.text, entry = null, message = null)
            }
            is TranscriptProcessor.Prepared.Dictation -> {
                val text = prepared.text
                val stt = recording.entry(text, provider, model, languageHint, fallbackDepth, sttMs)
                when (val plan = prepared.cleanup) {
                    TranscriptProcessor.CleanupPlan.Off -> deliver(token, text, stt, note)
                    is TranscriptProcessor.CleanupPlan.Skip -> deliver(token, text, stt.copy(failure = plan.failure), withNote(note, plan.message))
                    is TranscriptProcessor.CleanupPlan.Run -> {
                        val request =
                            CleanupRequest(
                                text = text,
                                prompt = CleanupLevel.promptFor(prefs),
                                reasoning = PostProcessor.Reasoning.fromKey(prefs.getString(AppPrefs.KEY_REASONING, "off")),
                                languageHint = stt.lang,
                                keepTerms = lookups.outputTerms(),
                                toneInstruction = lookups.toneInstruction(targetOf(token)?.let(field::packageOf)),
                            )
                        threads.post {
                            if (token != attemptToken) return@post
                            ui.progress(strings.get(R.string.service_cleaning))
                            startCleanup(request, plan.providers, stt, token, note)
                        }
                    }
                }
            }
        }
    }

    /** Main thread. Cleanup counterpart of [startStt]: same chain, same fallback rule. */
    private fun startCleanup(
        request: CleanupRequest,
        usable: List<Provider>,
        stt: HistoryEntry,
        token: Long,
        note: String?,
    ) {
        val level = CleanupLevel.current(prefs)
        val reasoning = request.reasoning
        val detail = { provider: Provider -> "${ProviderConfig.chatModelFor(prefs, provider)}, ${level.key}, ${reasoning.label}" }
        chainRun =
            // A provider that keeps the connection open without answering is
            // treated like any other failure after CLEANUP_ATTEMPT_MS: the
            // next provider is tried, and in the end the words go in as spoken.
            newChain(ProviderConfig.Purpose.CHAT, usable, token, "Cleanup", logAccepted = false, timeoutMs = CLEANUP_ATTEMPT_MS, detail = detail)
                .runCleanup(chatTransport, request) { o ->
                    when (o) {
                        is ChainOutcome.Accepted ->
                            // The guard is O(words²): never on the main thread.
                            threads.background("verbatide-guard") {
                                if (token != attemptToken) return@background
                                val guardOn = prefs.getBoolean(CleanupLevel.KEY_GUARD, CleanupLevel.DEF_GUARD)
                                val s = processor.accept(request.text, o.text, level, request.toneInstruction.isNotBlank(), guardOn)
                                val name = o.provider.displayName
                                val v = s.verdict
                                if (v is CleanupGuard.Verdict.Reject && !s.cleaned) {
                                    log.diag("Cleanup $name rejected: changed ${v.percent}% of words (allowed ${(v.allowed * 100).toInt()}%)")
                                } else {
                                    log.diag("Cleanup $name OK in ${o.ms}ms, ${o.text.length} chars, ${((v?.changeRatio ?: 0.0) * 100).toInt()}% changed")
                                }
                                val entry = s.toEntry(stt, o.provider.name.lowercase(), ProviderConfig.chatModelFor(prefs, o.provider), reasoning, o.ms)
                                deliver(token, s.text, entry, withNote(note, s.message))
                            }
                        is ChainOutcome.Failed -> {
                            val s = processor.failed(request.text, o.error)
                            deliver(token, s.text, stt.copy(failure = s.failure.orEmpty()), withNote(note, s.message))
                        }
                    }
                }
    }

    /**
     * [note] says the audio went to a cloud provider because the on-device
     * model was not ready. The user turned that fallback on but must still be
     * told each time, whatever cleanup did afterwards.
     */
    private fun withNote(
        note: String?,
        message: String?,
    ): String? = listOfNotNull(note, message).joinToString("\n").ifEmpty { null }

    /**
     * Final step: insert [text] into the captured field, record [entry], tell
     * the user what happened, return to idle. [message] adds context (e.g. the
     * guard kept the raw words); the insertion outcome is always reported.
     */
    private fun deliver(
        token: Long,
        text: String,
        entry: HistoryEntry?,
        message: String?,
    ) {
        threads.background("verbatide-insert") {
            if (token != attemptToken) return@background
            val keep = prefs.getBoolean(AppPrefs.KEY_KEEP_CLIPBOARD, false)
            // Accessibility actions and the clipboard are IPC into the
            // foreground app; off the main thread, a slow app cannot freeze
            // the bubble while it answers.
            val outcome = field.insert(targetOf(token), text, keep)
            threads.post { report(token, outcome, entry, message) }
        }
    }

    /** Main thread: history and the message for an insertion that already happened. */
    private fun report(
        token: Long,
        outcome: TextInjector.Outcome,
        entry: HistoryEntry?,
        message: String?,
    ) {
        if (outcome == TextInjector.Outcome.REFUSED) {
            // The field turned into a password field: the text went
            // nowhere, and it does not go into history either.
            recording.discard(token)
        } else {
            // The text was inserted even if this dictation was cancelled or
            // replaced since, so it gets its entry; record() leaves a newer
            // dictation's audio alone.
            entry?.let { recording.record(it.copy(ts = clock.nowMs()), epochOf(token), token) }
        }
        val outcomeText =
            when (outcome) {
                TextInjector.Outcome.INSERTED, TextInjector.Outcome.PASTED -> null
                TextInjector.Outcome.COPIED -> strings.get(R.string.service_outcome_copied)
                TextInjector.Outcome.NO_FIELD -> strings.get(R.string.service_outcome_no_field)
                TextInjector.Outcome.REFUSED -> strings.get(R.string.service_outcome_refused)
                TextInjector.Outcome.NOT_DELIVERED -> strings.get(R.string.service_outcome_not_delivered)
            }
        val full = listOfNotNull(attempt(token)?.notice, message, outcomeText).joinToString("\n")
        finish(token, full.ifBlank { strings.get(R.string.service_inserted) }, if (full.isBlank()) 1200 else 5000)
    }

    companion object {
        private const val SAMPLE_RATE = AudioCapture.SAMPLE_RATE

        /** Longest one cleanup attempt may take: generous for a long text, short of "stuck". */
        private const val CLEANUP_ATTEMPT_MS = 60_000L

        /** How long a failed dictation's audio stays for a retry when the user keeps no recordings. */
        const val RETRY_AUDIO_MS = 24 * 3600_000L
    }
}

package com.julianrottenberg.verbatide.robolectric

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.CleanupLevel
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.PostProcessor
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.TranscriberClient
import com.julianrottenberg.verbatide.ui.screens.HistoryUiState
import com.julianrottenberg.verbatide.ui.screens.HistoryViewModel
import com.julianrottenberg.verbatide.ui.screens.groupHistoryByDay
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The History screen's state holder on a real history file: paging, search,
 * delete, clear-all, and the two redo operations. Cloud calls are answered by
 * stubbed HTTP clients.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HistoryViewModelTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(app)

    private val scope = CoroutineScope(Dispatchers.Default)
    private lateinit var vm: HistoryViewModel

    @Volatile private var state = HistoryUiState()
    private val messages = CopyOnWriteArrayList<String>()
    private var collectors = emptyList<Job>()

    private lateinit var originalStt: OkHttpClient
    private lateinit var originalChat: OkHttpClient
    private var sttAnswer: Pair<Int, String> = 404 to "{}"
    private var chatAnswer: Pair<Int, String> = 404 to "{}"
    private val httpCalls = CopyOnWriteArrayList<String>()
    private var gate: CountDownLatch? = null

    private var clock = System.currentTimeMillis() - 10_000_000L

    @Before
    fun setUp() {
        SecurePrefs.allowPlaintext(app)
        // No Android Keystore under Robolectric: History is kept unencrypted, which the user agreed to.
        LocalData.allowPlain(app)
        originalStt = TranscriberClient.client
        originalChat = PostProcessor.client
        val stub =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    val chat = request.url.encodedPath.contains("chat/completions")
                    httpCalls += if (chat) "chat" else "stt"
                    gate?.await(10, TimeUnit.SECONDS)
                    val (code, body) = if (chat) chatAnswer else sttAnswer
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("m")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
        TranscriberClient.client = stub
        PostProcessor.client = stub
    }

    @After
    fun tearDown() {
        gate?.countDown()
        TranscriberClient.client = originalStt
        PostProcessor.client = originalChat
        collectors.forEach { it.cancel() }
        scope.cancel()
    }

    // ---- helpers --------------------------------------------------------------------------------

    private fun entry(
        text: String,
        ts: Long = ++clock,
        recording: String = "",
        raw: String = "",
        cleaned: Boolean = raw.isNotEmpty(),
    ) = HistoryEntry(ts = ts, text = text, provider = "groq", model = "whisper", recording = recording, rawText = raw, cleaned = cleaned, durMs = if (recording.isEmpty()) 0 else 1000)

    private fun store(vararg e: HistoryEntry) = e.forEach { assertTrue(HistoryManager.append(app, it, HistoryManager.epoch())) }

    private fun open(): HistoryViewModel {
        vm = HistoryViewModel(app)
        collectors =
            listOf(
                scope.launch(start = CoroutineStart.UNDISPATCHED) { vm.uiState.collect { state = it } },
                scope.launch(start = CoroutineStart.UNDISPATCHED) { vm.messages.collect { messages += it } },
            )
        await("first page") { !state.isLoading }
        return vm
    }

    /** Runs the main looper, moving its clock forward so debounce and delay fire, until [condition] holds. */
    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for: $what (state=$state, messages=$messages)" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    private fun str(id: Int, vararg a: Any) = app.getString(id, *a)

    private fun wav() = ByteArray(44 + 3200)

    private fun keepAudio() {
        prefs.edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, true).commit()
    }

    private fun stored() = HistoryManager.load(app)

    // ---- loading and paging ---------------------------------------------------------------------

    @Test fun `opening shows the newest entries first with the totals and day groups`() {
        store(entry("oldest"), entry("middle"), entry("newest"))

        open()

        assertEquals(listOf("newest", "middle", "oldest"), state.entries.map { it.text })
        assertEquals(state.entries, state.visible)
        assertEquals(3, state.totalCount)
        assertEquals(3, state.loadedLines)
        assertFalse(state.hasMore)
        assertTrue(state.historyEnabled)
        assertFalse(state.isLoading)
        assertEquals(3, state.days.sumOf { it.entries.size })
    }

    @Test fun `an empty history is an empty list, not a loading spinner`() {
        open()

        assertTrue(state.entries.isEmpty())
        assertEquals(0, state.totalCount)
        assertFalse(state.isLoading)
        assertFalse(state.hasMore)
    }

    @Test fun `history switched off is reported so the screen can say so`() {
        prefs.edit().putBoolean(HistoryManager.KEY_HISTORY_ENABLED, false).commit()

        open()

        assertFalse(state.historyEnabled)
    }

    @Test fun `a long history opens with one page and loads the rest when asked`() {
        val total = HistoryManager.PAGE_SIZE + 30
        store(*Array(total) { entry("entry $it") })

        open()

        assertEquals(HistoryManager.PAGE_SIZE, state.entries.size)
        assertEquals(total, state.totalCount)
        assertTrue(state.hasMore)
        assertEquals("entry ${total - 1}", state.entries.first().text)

        vm.loadMore()
        await("second page") { state.entries.size == total }

        assertFalse(state.hasMore)
        assertEquals(total, state.loadedLines)
        assertEquals("every entry once, newest first", (0 until total).reversed().map { "entry $it" }, state.entries.map { it.text })

        vm.loadMore()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nothing left to load", total, state.entries.size)
    }

    @Test fun `a dictation saved between two pages does not show the same entry twice`() {
        val total = HistoryManager.PAGE_SIZE + 30
        store(*Array(total) { entry("entry $it") })
        open()
        assertEquals(HistoryManager.PAGE_SIZE, state.entries.size)

        store(entry("dictated meanwhile"))
        vm.loadMore()
        await("second page") { state.entries.size > HistoryManager.PAGE_SIZE }

        val stamps = state.entries.map { it.ts }
        assertEquals("no duplicates", stamps.size, stamps.toSet().size)
        assertEquals("sorted newest first", stamps.sortedDescending(), stamps)
        assertEquals(total, state.entries.size)
    }

    @Test fun `reloading keeps the pages already loaded and picks up new entries`() {
        val total = HistoryManager.PAGE_SIZE + 30
        store(*Array(total) { entry("entry $it") })
        open()
        vm.loadMore()
        await("second page") { state.entries.size == total }

        store(entry("brand new"))
        vm.reload()
        await("reloaded") { state.totalCount == total + 1 }

        assertEquals("brand new", state.entries.first().text)
        assertEquals("the loaded depth survives a reload: as many lines as before, not one page", total, state.entries.size)
        assertEquals("entry 0 moved just past the loaded window", "entry 1", state.entries.last().text)
        assertTrue("so there is one more to load", state.hasMore)
    }

    @Test fun `a recording that no longer exists is not offered for play or re-transcribe`() {
        keepAudio()
        assertEquals("rec-live", RecordingStore.save(app, "rec-live", wav()))
        store(entry("has audio", recording = "rec-live"), entry("lost audio", recording = "rec-gone"))

        open()

        val byText = state.entries.associateBy { it.text }
        assertEquals("rec-live", byText.getValue("has audio").recording)
        assertEquals(1000, byText.getValue("has audio").durMs)
        assertEquals("", byText.getValue("lost audio").recording)
        assertEquals(0, byText.getValue("lost audio").durMs)
    }

    // ---- search ---------------------------------------------------------------------------------

    @Test fun `search finds entries by text or raw text, ignoring case, across the whole file`() {
        store(
            entry("Quarterly BUDGET review"),
            entry("cleaned words", raw = "um the budget um words"),
            *Array(HistoryManager.PAGE_SIZE + 10) { entry("filler $it") },
            entry("unrelated note"),
        )
        open()
        assertFalse("the two matches are older than the first page", state.entries.any { it.text.contains("budget", true) })

        vm.setQuery("  budget ")
        await("search results") { state.searchActive && !state.searching }

        assertEquals(setOf("Quarterly BUDGET review", "cleaned words"), state.visible.map { it.text }.toSet())
        assertFalse("paging is off while a search is active", state.hasMore)
        assertFalse(state.searchCapped)
        assertEquals(2, state.days.sumOf { it.entries.size })
    }

    @Test fun `search also matches the provider summary line`() {
        store(entry("hello"), entry("world"))
        open()

        vm.setQuery("whisper")
        await("search results") { state.searchActive && !state.searching }

        assertEquals(2, state.visible.size)
    }

    @Test fun `a query with no match shows an empty result, and clearing the query brings the list back`() {
        store(entry("alpha"), entry("beta"))
        open()

        vm.setQuery("zzz")
        await("empty result") { state.searchActive && !state.searching }
        assertTrue(state.visible.isEmpty())
        assertEquals("the unfiltered entries are still held", 2, state.entries.size)

        vm.setQuery("   ")
        await("search off") { !state.searchActive }
        assertEquals(listOf("beta", "alpha"), state.visible.map { it.text })
    }

    @Test fun `a search is marked capped once there are more matches than the limit`() {
        store(*Array(HistoryManager.SEARCH_LIMIT + 5) { entry("match $it") })
        open()

        vm.setQuery("match")
        await("capped result") { state.searchActive && !state.searching }

        assertTrue(state.searchCapped)
        assertEquals(HistoryManager.SEARCH_LIMIT, state.visible.size)
    }

    // ---- delete ---------------------------------------------------------------------------------

    @Test fun `deleting an entry removes it from the list, the file and its audio, and says so`() {
        keepAudio()
        RecordingStore.save(app, "rec-1", wav())
        val doomed = entry("delete me", recording = "rec-1")
        store(entry("keep me"), doomed)
        open()

        vm.delete(state.entries.first { it.text == "delete me" })
        await("deleted") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.history_entry_deleted)), messages.toList())
        assertEquals(listOf("keep me"), state.entries.map { it.text })
        assertEquals(1, state.totalCount)
        assertEquals(1, state.loadedLines)
        assertEquals(listOf("keep me"), stored().map { it.text })
        assertFalse("the recording goes with the entry", RecordingStore.exists(app, "rec-1"))
    }

    @Test fun `deleting an entry also drops it from the open search results`() {
        store(entry("match one"), entry("match two"))
        open()
        vm.setQuery("match")
        await("search results") { state.searchActive && !state.searching }

        vm.delete(state.visible.first { it.text == "match one" })
        await("deleted") { messages.isNotEmpty() }
        await("results refreshed") { state.visible.map { it.text } == listOf("match two") }

        assertEquals(listOf("match two"), state.visible.map { it.text })
    }

    @Test fun `a delete the file cannot record keeps the row and reports it`() {
        store(entry("stays"))
        open()
        // A non-empty directory where the rewrite's temp file goes makes it fail
        // for any user (a read-only folder would not: CI runs as root).
        val blocker = java.io.File(HistoryManager.historyFile(app).path + ".tmp")
        assertTrue(blocker.mkdirs() && java.io.File(blocker, "keep").createNewFile())
        try {
            vm.delete(state.entries.single())
            await("message") { messages.isNotEmpty() }
        } finally {
            blocker.deleteRecursively()
        }

        assertEquals(listOf(str(R.string.history_entry_not_deleted)), messages.toList())
        assertEquals(listOf("stays"), state.entries.map { it.text })
        assertEquals(1, state.totalCount)
        assertEquals(listOf("stays"), stored().map { it.text })
    }

    // ---- clear all ------------------------------------------------------------------------------

    @Test fun `clearing all removes the history and every kept recording`() {
        keepAudio()
        RecordingStore.save(app, "rec-1", wav())
        RecordingStore.save(app, "rec-2", wav())
        store(entry("a", recording = "rec-1"), entry("b", recording = "rec-2"))
        open()
        val epoch = HistoryManager.epoch()

        vm.clearAll()
        await("cleared") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.history_cleared)), messages.toList())
        assertTrue(state.entries.isEmpty())
        assertEquals(0, state.totalCount)
        assertEquals(0, state.loadedLines)
        assertFalse(state.hasMore)
        assertTrue(stored().isEmpty())
        assertEquals(0, RecordingStore.count(app))
        assertTrue("an in-flight dictation is fenced off", HistoryManager.epoch() > epoch)
    }

    @Test fun `a clear that leaves recordings behind does not claim success`() {
        keepAudio()
        RecordingStore.save(app, "rec-1", wav())
        store(entry("a", recording = "rec-1"))
        open()
        val recordings = RecordingStore.dir(app)
        assertTrue(recordings.setWritable(false))
        try {
            // Root deletes from a read-only folder anyway (CI runs as root).
            org.junit.Assume.assumeTrue("needs a user that file permissions apply to", !recordings.canWrite())
            vm.clearAll()
            await("message") { messages.isNotEmpty() }
        } finally {
            recordings.setWritable(true)
        }

        assertEquals(listOf(str(R.string.history_clear_failed)), messages.toList())
        assertTrue("the audio that could not be deleted is still on the phone", RecordingStore.exists(app, "rec-1"))
    }

    @Test fun `clearing all while a search is open empties the results too`() {
        store(entry("match"))
        open()
        vm.setQuery("match")
        await("search results") { state.searchActive && !state.searching && state.visible.size == 1 }

        vm.clearAll()
        await("cleared") { messages.isNotEmpty() }
        await("search re-ran") { state.visible.isEmpty() && !state.searching }

        assertTrue(state.visible.isEmpty())
    }

    // ---- re-transcribe --------------------------------------------------------------------------

    private fun groqStt() {
        SecurePrefs.putSttApiKey(app, "stt-key", Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.STT, listOf(Provider.GROQ))
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, false).commit()
    }

    private fun groqChat() {
        SecurePrefs.putChatApiKey(app, "chat-key", Provider.GROQ)
        ProviderConfig.saveChain(prefs, ProviderConfig.Purpose.CHAT, listOf(Provider.GROQ))
    }

    @Test fun `re-transcribing replaces the entry's text and resets every cleanup field`() {
        keepAudio()
        groqStt()
        RecordingStore.save(app, "rec-1", wav())
        val original =
            entry("garbled text", recording = "rec-1", raw = "raw garbled").copy(
                provider = "openai", model = "old-model", fallbackDepth = 2, cleanupProvider = "groq", cleanupModel = "llama",
                reasoning = "low", cleanupMs = 900, failure = "cleanup failed: x", lang = "de",
            )
        store(original)
        open()
        sttAnswer = 200 to """{"text":"the right words","language":"english"}"""

        vm.retranscribe(state.entries.single())
        await("done") { messages.isNotEmpty() }
        await("reloaded") { state.busyOperation == null && state.entries.singleOrNull()?.text == "the right words" }

        assertEquals(listOf(str(R.string.history_retranscribed, "Groq")), messages.toList())
        val e = stored().single()
        assertEquals(original.ts, e.ts)
        assertEquals("the right words", e.text)
        assertEquals("", e.rawText)
        assertFalse(e.cleaned)
        assertEquals("groq", e.provider)
        assertEquals(ProviderConfig.sttModelFor(prefs, Provider.GROQ), e.model)
        assertEquals("english", e.lang)
        assertEquals(0, e.fallbackDepth)
        assertEquals("", e.cleanupProvider)
        assertEquals("", e.cleanupModel)
        assertEquals("", e.reasoning)
        assertEquals(0L, e.cleanupMs)
        assertEquals("", e.failure)
        assertEquals("the recording stays linked", "rec-1", e.recording)
        assertEquals(1, httpCalls.size)
    }

    @Test fun `a retry that works deletes the audio that was kept only for it`() {
        groqStt()
        RecordingStore.save(app, "retry-1", wav())
        val failed = entry("", recording = "retry-1").copy(failure = "HTTP 503", audioUntil = System.currentTimeMillis() + 3600_000L)
        store(failed)
        open()
        sttAnswer = 200 to """{"text":"said again"}"""

        vm.retranscribe(state.entries.single())
        await("reloaded") { state.busyOperation == null && state.entries.singleOrNull()?.text == "said again" }

        val e = stored().single()
        assertEquals("", e.recording)
        assertEquals(0L, e.audioUntil)
        assertFalse(RecordingStore.exists(app, "retry-1"))
    }

    @Test fun `a retry that fails again keeps the audio for its day`() {
        groqStt()
        RecordingStore.save(app, "retry-1", wav())
        val until = System.currentTimeMillis() + 3600_000L
        store(entry("", recording = "retry-1").copy(failure = "HTTP 503", audioUntil = until))
        open()
        sttAnswer = 500 to "{}"

        vm.retranscribe(state.entries.single())
        await("done") { messages.isNotEmpty() && state.busyOperation == null }

        assertEquals("retry-1", stored().single().recording)
        assertEquals(until, stored().single().audioUntil)
        assertTrue(RecordingStore.exists(app, "retry-1"))
    }

    @Test fun `a failed re-transcription leaves the entry as it was and shows the reason`() {
        keepAudio()
        groqStt()
        RecordingStore.save(app, "rec-1", wav())
        store(entry("original", recording = "rec-1"))
        open()
        sttAnswer = 500 to "{}"

        vm.retranscribe(state.entries.single())
        await("message") { messages.isNotEmpty() }
        await("idle") { state.busyOperation == null }

        assertEquals(listOf(str(R.string.history_transcription_failed, "HTTP 500 (provider error)")), messages.toList())
        assertEquals("original", stored().single().text)
    }

    @Test fun `an entry whose audio file vanished is reported and nothing is sent`() {
        keepAudio()
        groqStt()
        RecordingStore.save(app, "rec-1", wav())
        store(entry("original", recording = "rec-1"))
        open()
        val victim = state.entries.single()
        RecordingStore.delete(app, "rec-1")

        vm.retranscribe(victim)
        await("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.history_recording_missing)), messages.toList())
        assertTrue(httpCalls.isEmpty())
    }

    @Test fun `an entry without kept audio cannot be re-transcribed`() {
        groqStt()
        store(entry("no audio"))
        open()

        vm.retranscribe(state.entries.single())
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(messages.isEmpty())
        assertNull(state.busyOperation)
        assertTrue(httpCalls.isEmpty())
    }

    @Test fun `while one redo runs the entry is marked busy and a second redo is ignored`() {
        keepAudio()
        groqStt()
        RecordingStore.save(app, "rec-1", wav())
        RecordingStore.save(app, "rec-2", wav())
        store(entry("first", recording = "rec-1"), entry("second", recording = "rec-2"))
        open()
        gate = CountDownLatch(1)
        sttAnswer = 200 to """{"text":"redone"}"""
        val first = state.entries.first { it.text == "first" }

        vm.retranscribe(first)
        await("busy") { state.busyEntryTs == first.ts }
        assertEquals(com.julianrottenberg.verbatide.ui.screens.HistoryOperation.RETRANSCRIBE, state.busyOperation)
        assertTrue(state.isBusy)
        vm.retranscribe(state.entries.first { it.text == "second" })
        vm.rerunCleanup(state.entries.first { it.text == "second" })
        gate!!.countDown()
        await("done") { messages.isNotEmpty() && state.busyOperation == null }

        assertEquals("only the first redo ran", 1, httpCalls.size)
        assertEquals(1, messages.size)
        assertEquals(setOf("redone", "second"), stored().map { it.text }.toSet())
    }

    @Test fun `a redo that finishes after its entry was deleted does not bring the entry back`() {
        keepAudio()
        groqStt()
        RecordingStore.save(app, "rec-1", wav())
        store(entry("doomed", recording = "rec-1"))
        open()
        gate = CountDownLatch(1)
        sttAnswer = 200 to """{"text":"zombie"}"""
        val doomed = state.entries.single()

        vm.retranscribe(doomed)
        await("request in flight") { httpCalls.isNotEmpty() }
        assertTrue(HistoryManager.removeByTs(app, doomed.ts))
        gate!!.countDown()
        await("message") { messages.isNotEmpty() }
        await("idle") { state.busyOperation == null }

        assertEquals(listOf(str(R.string.history_entry_gone)), messages.toList())
        assertTrue(stored().isEmpty())
    }

    // ---- re-run cleanup -------------------------------------------------------------------------

    @Test fun `re-running cleanup stores the cleaned text and keeps the original as raw text`() {
        groqChat()
        store(entry("hello there um"))
        open()
        chatAnswer = 200 to """{"choices":[{"message":{"content":"hello there"}}]}"""

        vm.rerunCleanup(state.entries.single())
        await("message") { messages.isNotEmpty() }
        await("reloaded") { state.busyOperation == null && state.entries.singleOrNull()?.cleaned == true }

        assertEquals(listOf(str(R.string.history_cleaned_with, "Groq")), messages.toList())
        val e = stored().single()
        assertEquals("hello there", e.text)
        assertEquals("hello there um", e.rawText)
        assertTrue(e.cleaned)
        assertEquals("groq", e.cleanupProvider)
        assertEquals(ProviderConfig.chatModelFor(prefs, Provider.GROQ), e.cleanupModel)
        assertEquals("", e.failure)
    }

    @Test fun `a second cleanup starts from the raw text, not from the earlier cleaned text`() {
        groqChat()
        store(entry("Hello there.", raw = "hello there um"))
        open()
        chatAnswer = 200 to """{"choices":[{"message":{"content":"hello there"}}]}"""

        vm.rerunCleanup(state.entries.single())
        await("message") { messages.isNotEmpty() }
        await("idle") { state.busyOperation == null }

        assertEquals("hello there um", stored().single().rawText)
    }

    @Test fun `a cleanup that rewrites too much is not saved when the guard is on`() {
        groqChat()
        store(entry("the quick brown fox jumps over the lazy dog today"))
        open()
        chatAnswer = 200 to """{"choices":[{"message":{"content":"Completely different sentence about quarterly budgets and invoices."}}]}"""

        vm.rerunCleanup(state.entries.single())
        await("message") { messages.isNotEmpty() }
        await("idle") { state.busyOperation == null }

        val level = app.getString(CleanupLevel.current(prefs).titleRes)
        assertTrue(messages.single(), messages.single().startsWith("Kept your words: cleanup changed"))
        assertTrue(messages.single().endsWith("(more than $level allows)"))
        assertEquals("the entry is untouched", "the quick brown fox jumps over the lazy dog today", stored().single().text)
        assertFalse(stored().single().cleaned)
    }

    @Test fun `the same rewrite is saved when the guard is switched off`() {
        groqChat()
        prefs.edit().putBoolean(CleanupLevel.KEY_GUARD, false).commit()
        store(entry("the quick brown fox jumps over the lazy dog today"))
        open()
        chatAnswer = 200 to """{"choices":[{"message":{"content":"Completely different sentence."}}]}"""

        vm.rerunCleanup(state.entries.single())
        await("message") { messages.isNotEmpty() }
        await("idle") { state.busyOperation == null }

        assertEquals("Completely different sentence.", stored().single().text)
    }

    @Test fun `a failing cleanup provider shows the error and keeps the entry`() {
        groqChat()
        store(entry("keep this"))
        open()
        chatAnswer = 500 to "{}"

        vm.rerunCleanup(state.entries.single())
        await("message") { messages.isNotEmpty() }
        await("idle") { state.busyOperation == null }

        assertEquals(listOf(str(R.string.history_cleanup_failed, "HTTP 500 (provider error)")), messages.toList())
        assertEquals("keep this", stored().single().text)
    }

    @Test fun `without a cleanup key the user is told where to add one`() {
        store(entry("keep this"))
        open()

        vm.rerunCleanup(state.entries.single())
        await("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.history_cleanup_failed, str(R.string.redo_no_cleanup_provider))), messages.toList())
        assertTrue(httpCalls.isEmpty())
    }

    @Test fun `an entry with no text has nothing to clean`() {
        groqChat()
        store(entry(""))
        open()

        vm.rerunCleanup(state.entries.single())
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(messages.isEmpty())
        assertNull(state.busyOperation)
        assertTrue(httpCalls.isEmpty())
    }

    // ---- playback -------------------------------------------------------------------------------

    @Test fun `playing an entry without audio does nothing`() {
        store(entry("silent"))
        open()

        vm.togglePlayback(state.entries.single())
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(state.playingRecordingId)
        assertTrue(messages.isEmpty())
    }

    @Test fun `playing a recording whose file is gone says so instead of staying silent`() {
        keepAudio()
        RecordingStore.save(app, "rec-1", wav())
        store(entry("has audio", recording = "rec-1"))
        open()
        val victim = state.entries.single()
        RecordingStore.delete(app, "rec-1")

        vm.togglePlayback(victim)
        await("message") { messages.isNotEmpty() }

        assertEquals(listOf(str(R.string.history_recording_missing)), messages.toList())
        assertNull(state.playingRecordingId)
    }

    @Test fun `stopping playback with nothing playing is harmless`() {
        open()

        vm.stopPlayback()

        assertNull(state.playingRecordingId)
    }

    // ---- grouping by day ------------------------------------------------------------------------

    private fun noon(daysAgo: Long) =
        LocalDate.now().minusDays(daysAgo).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun `entries are grouped under Today, Yesterday and their date, newest day first`() {
        val entries =
            listOf(
                entry("t2", ts = noon(0) + 5000),
                entry("t1", ts = noon(0)),
                entry("y", ts = noon(1)),
                entry("old", ts = noon(30)),
            )

        val days = groupHistoryByDay(entries, "Today", "Yesterday")

        assertEquals(listOf("Today", "Yesterday"), days.take(2).map { it.label })
        assertEquals(listOf("t2", "t1"), days[0].entries.map { it.text })
        assertEquals(3, days.size)
        assertEquals(LocalDate.now().minusDays(30), days[2].date)
        assertTrue("an older day is labelled with its date, not a word", days[2].label !in setOf("Today", "Yesterday"))
        assertEquals(days.map { it.date }.sortedDescending(), days.map { it.date })
    }

    @Test fun `no entries means no day groups`() {
        assertTrue(groupHistoryByDay(emptyList(), "Today", "Yesterday").isEmpty())
    }
}

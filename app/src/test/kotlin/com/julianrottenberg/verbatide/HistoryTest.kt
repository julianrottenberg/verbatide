package com.julianrottenberg.verbatide

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * History is append-trimmed, so the file's order is load-bearing: the trimmer
 * drops from the front and assumes that front is the oldest entry. A delete
 * used to rewrite the file newest-first, which turned the next over-cap append
 * into "throw away the newest dictation". These pin the order down.
 */
class HistoryTest {
    private fun tempFile(): File = Files.createTempDirectory("history-test").toFile().resolve("history.json")

    private fun entry(
        ts: Long,
        text: String,
    ) = HistoryEntry(ts = ts, text = text, provider = "test")

    private fun ts(i: Int) = 1_700_000_000_000L + i

    @Test
    fun `trimming after a delete keeps the newest entries`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())

        for (i in 1..4) store.append(entry(ts(i), "e$i"), now = ts(10), maxBytes = 0, maxDays = 0)
        store.removeByTs(ts(2))

        // Trimming goes down to 90% of the cap: this cap leaves room for two
        // equal-sized entries after the trim.
        val oneSize = file.readLines().first { it.isNotBlank() }.toByteArray().size + 1L
        val cap = oneSize * 23 / 10

        store.append(entry(ts(5), "e5"), now = ts(10), maxBytes = cap, maxDays = 0)

        val kept = store.load().map { it.text }.toSet()
        assertEquals(setOf("e4", "e5"), kept)
        assertFalse(file.readText().contains("\"e1\""))
        assertFalse(file.readText().contains("\"e3\""))
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `every writer leaves the file oldest first`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        for (i in 1..3) store.append(entry(ts(i), "e$i"), now = ts(10), maxBytes = 0, maxDays = 0)

        fun order() = file.readLines().filter { it.isNotBlank() }.map { org.json.JSONObject(it).getLong("ts") }

        assertEquals(listOf(ts(1), ts(2), ts(3)), order())

        store.removeByTs(ts(2))
        assertEquals(listOf(ts(1), ts(3)), order())

        store.replace(ts(1), entry(ts(1), "e1-clean"))
        assertEquals(listOf(ts(1), ts(3)), order())

        // A file written newest-first by an older build is sorted on the next write.
        val reversed = JSONArray().put(entryJson(entry(ts(3), "e3"))).put(entryJson(entry(ts(1), "e1")))
        file.writeText(reversed.toString())
        // (Removing an id that isn't there writes nothing, so use a real write.)
        store.replace(ts(1), entry(ts(1), "e1"))
        assertEquals(listOf(ts(1), ts(3)), order())

        file.parentFile.deleteRecursively()
    }

    private fun entryJson(e: HistoryEntry) =
        org.json.JSONObject()
            .put("ts", e.ts)
            .put("text", e.text)
            .put("provider", e.provider)

    @Test
    fun `clear removes the corrupt sidecar and the temp file`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())

        // An unreadable line is moved aside by any read.
        file.writeText("{not json\n")
        assertTrue(store.load().isEmpty())

        val (main, corrupt, temp) = HistoryManager.filesFor(file)
        assertTrue("the damaged line should be kept aside: $corrupt", corrupt.readText().contains("{not json"))
        assertFalse(main.readText().contains("{not json"))
        temp.writeText("partial")

        store.clear()

        assertFalse(corrupt.exists())
        assertFalse(temp.exists())
        assertFalse(main.exists())
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `files lists the main file, the sidecar and the temp file`() {
        val main = File("/tmp/whatever/transcription_history.json")
        val files = HistoryManager.filesFor(main)
        assertEquals(3, files.size)
        assertTrue(files.contains(main))
        assertTrue(files.contains(File(main.parentFile, "transcription_history.json.corrupt")))
        assertTrue(files.contains(File(main.parentFile, "transcription_history.json.tmp")))
    }

    @Test
    fun `a redo that finishes after a clear does not resurrect the entry`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        store.append(entry(ts(1), "original"))
        store.clear()
        org.junit.Assert.assertFalse(store.replace(ts(1), entry(ts(1), "late redo result")))
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun `a failed write is reported, not treated as saved`() {
        // A read-only directory makes every write fail.
        val dir = Files.createTempDirectory("history-ro").toFile()
        val store = HistoryManager.HistoryStore(dir.resolve("history.json"), FakePrefs())
        dir.setWritable(false)
        try {
            org.junit.Assume.assumeFalse("running as root, cannot make a directory read-only", dir.canWrite())
            org.junit.Assert.assertNull(store.append(entry(ts(1), "lost")))
        } finally {
            dir.setWritable(true)
        }
    }

    @Test
    fun `an append writes one line instead of rewriting the file`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        store.append(entry(ts(1), "e1"), now = ts(10), maxBytes = 0, maxDays = 0)
        val before = file.readText()
        val result = store.append(entry(ts(2), "e2"), now = ts(10), maxBytes = 0, maxDays = 0)
        assertTrue(file.readText().startsWith(before))
        assertEquals(2, file.readLines().count { it.isNotBlank() })
        org.junit.Assert.assertNull("no retention pass was needed", result!!.kept)
    }

    @Test
    fun `the old single-array format is converted on the next write`() {
        val file = tempFile()
        file.writeText(JSONArray().put(entryJson(entry(ts(2), "old2"))).put(entryJson(entry(ts(1), "old1"))).toString())
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        assertEquals(listOf("old2", "old1"), store.load().map { it.text })
        store.append(entry(ts(3), "new"), now = ts(10), maxBytes = 0, maxDays = 0)
        assertFalse(file.readText().trimStart().startsWith("["))
        assertEquals(listOf("new", "old2", "old1"), store.load().map { it.text })
    }

    @Test
    fun `a damaged line costs only that line`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        store.append(entry(ts(1), "keep1"), now = ts(10), maxBytes = 0, maxDays = 0)
        // Cut off mid-line, without a trailing newline, as a crash would leave it.
        file.appendText("{\"ts\": 2, \"text\": \"cut off by a cra")
        store.append(entry(ts(3), "keep3"), now = ts(10), maxBytes = 0, maxDays = 0)
        assertEquals(setOf("keep1", "keep3"), store.load().map { it.text }.toSet())
    }

    @Test
    fun `latest reads the newest entry with text from the end`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        // Enough entries to span several 64 kB blocks.
        for (i in 1..2000) store.append(entry(ts(i), "dictation number $i ".repeat(4)), now = ts(3000), maxBytes = 0, maxDays = 0)
        store.append(entry(ts(2001), ""), now = ts(3000), maxBytes = 0, maxDays = 0)
        assertEquals(ts(2000), store.latest()!!.ts)
        assertEquals(2001, store.count())
    }

    @Test
    fun `latest and count work on the old array format and on an empty store`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        org.junit.Assert.assertNull(store.latest())
        assertEquals(0, store.count())
        file.writeText(JSONArray().put(entryJson(entry(ts(1), "a"))).put(entryJson(entry(ts(2), "b"))).toString())
        assertEquals("b", store.latest()!!.text)
        assertEquals(2, store.count())
    }

    @Test
    fun `after a trim the next append at the cap does not rewrite the whole file`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        store.append(entry(ts(1), "e01"), now = ts(100), maxBytes = 0, maxDays = 0)
        val oneSize = file.readLines().first { it.isNotBlank() }.toByteArray().size + 1L
        val cap = oneSize * 10
        for (i in 2..11) store.append(entry(ts(i), "e%02d".format(i)), now = ts(100), maxBytes = cap, maxDays = 0)
        assertTrue("trimmed below the cap", file.length() <= cap * 9 / 10)
        val next = store.append(entry(ts(12), "e12"), now = ts(100), maxBytes = cap, maxDays = 0)
        assertEquals("a plain append, no rewrite", null, next?.kept)
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `recovery data older than the retention period is deleted at the next compaction`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        val sidecar = File(file.parentFile, file.name + ".corrupt")
        sidecar.writeText("{\"ts\":1,\"text\":\"an old damaged transcript\"\n")
        val now = ts(0) + 100L * 24 * 3600_000L
        sidecar.setLastModified(now - 91L * 24 * 3600_000L)
        store.append(entry(now, "fresh"), now = now, maxBytes = 0, maxDays = 90)
        assertFalse("damaged lines with transcript text follow the retention period", sidecar.exists())
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `pages run newest first from the end and do not overlap`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        for (i in 1..7) store.append(entry(ts(i), "e$i"), now = ts(10), maxBytes = 0, maxDays = 0)

        val first = store.page(skip = 0, limit = 3)
        assertEquals(listOf("e7", "e6", "e5"), first.entries.map { it.text })
        assertEquals(3, first.lines)
        assertTrue(first.hasMore)

        val second = store.page(skip = first.lines, limit = 3)
        assertEquals(listOf("e4", "e3", "e2"), second.entries.map { it.text })
        assertTrue(second.hasMore)

        val last = store.page(skip = first.lines + second.lines, limit = 3)
        assertEquals(listOf("e1"), last.entries.map { it.text })
        assertEquals(1, last.lines)
        assertFalse(last.hasMore)
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `a damaged line uses up its place in the page but is not shown`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        store.append(entry(ts(1), "e1"), now = ts(10), maxBytes = 0, maxDays = 0)
        file.appendText("{\"ts\": 5, \"text\": \"cut off\n")
        store.append(entry(ts(3), "e3"), now = ts(10), maxBytes = 0, maxDays = 0)

        val page = store.page(skip = 0, limit = 2)
        assertEquals(listOf("e3"), page.entries.map { it.text })
        assertEquals(2, page.lines)
        assertTrue(page.hasMore)
        assertEquals(listOf("e1"), store.page(skip = 2, limit = 2).entries.map { it.text })
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `reading from the end survives lines longer than one read block`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        val long = "x".repeat(200 * 1024)
        store.append(entry(ts(1), "first"), now = ts(10), maxBytes = 0, maxDays = 0)
        store.append(entry(ts(2), long), now = ts(10), maxBytes = 0, maxDays = 0)
        store.append(entry(ts(3), ""), now = ts(10), maxBytes = 0, maxDays = 0)

        assertEquals(long, store.latest()?.text)
        assertEquals(listOf(ts(3), ts(2), ts(1)), store.page(skip = 0, limit = 10).entries.map { it.ts })
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `search keeps the newest matches and says when it stopped early`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        for (i in 1..6) store.append(entry(ts(i), if (i % 2 == 0) "Apple $i" else "pear $i"), now = ts(10), maxBytes = 0, maxDays = 0)

        val all = store.search(limit = 10) { HistoryManager.searchText(it).contains("apple") }
        assertEquals(listOf("Apple 6", "Apple 4", "Apple 2"), all.entries.map { it.text })
        assertFalse(all.capped)

        val capped = store.search(limit = 2) { HistoryManager.searchText(it).contains("apple") }
        assertEquals(listOf("Apple 6", "Apple 4"), capped.entries.map { it.text })
        assertTrue(capped.capped)

        var checks = 0
        val stopped = store.search(limit = 10, keepGoing = { ++checks < 2 }) { true }
        assertEquals("a cancelled search stops reading", 1, stopped.entries.size)
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `search finds provider and model names from the summary line`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        store.append(HistoryEntry(ts = ts(1), text = "hello", provider = "Groq", model = "whisper-large-v3"), now = ts(10), maxBytes = 0, maxDays = 0)
        store.append(entry(ts(2), "other"), now = ts(10), maxBytes = 0, maxDays = 0)

        val found = store.search(limit = 10) { HistoryManager.searchText(it).contains("whisper-large") }
        assertEquals(listOf("hello"), found.entries.map { it.text })
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `the old single-array format pages and searches too`() {
        val file = tempFile()
        val arr = JSONArray()
        for (i in 1..3) arr.put(org.json.JSONObject().put("ts", ts(i)).put("text", "e$i").put("provider", "p"))
        file.writeText(arr.toString())
        val store = HistoryManager.HistoryStore(file, FakePrefs())

        assertEquals(listOf("e3", "e2"), store.page(skip = 0, limit = 2).entries.map { it.text })
        assertEquals(listOf("e1"), store.page(skip = 2, limit = 2).entries.map { it.text })
        assertEquals(listOf("e2"), store.search(limit = 5) { it.text == "e2" }.entries.map { it.text })
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `a history that cannot be read is not tidied down to the newest entry`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        for (i in 1..3) store.append(entry(ts(i), "e$i"), now = ts(10), maxBytes = 0, maxDays = 0)
        file.setReadable(false)
        org.junit.Assume.assumeTrue("needs a user that file permissions apply to", !file.canRead())
        try {
            assertEquals("unreadable is not empty", null, store.loadOrNull())
            // Over the size cap, so a compaction is due; it must not rewrite
            // the file from a read that failed.
            val appended = store.append(entry(ts(4), "e4"), now = ts(10), maxBytes = 1, maxDays = 0)
            assertTrue("the new line is still written", appended != null)
            assertTrue("the skipped tidy is reported", appended!!.tidySkipped)
        } finally {
            file.setReadable(true)
        }
        assertEquals(listOf("e4", "e3", "e2", "e1"), store.load().map { it.text })
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `a half-written last line is skipped by the readers that take no lock`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        for (i in 1..2) store.append(entry(ts(i), "e$i"), now = ts(10), maxBytes = 0, maxDays = 0)
        // An append caught mid-write: the JSON is complete but the newline is not there yet.
        file.appendText("{\"ts\":${ts(3)},\"text\":\"e3\",\"provider\":\"test\"}")
        val page = store.page(skip = 0, limit = 10)
        assertEquals(listOf("e2", "e1"), page.entries.map { it.text })
        assertEquals(2, page.lines)
        assertEquals("e2", store.latest()?.text)
        file.appendText("\n")
        assertEquals("once finished it is read", "e3", store.latest()?.text)
        file.parentFile.deleteRecursively()
    }

    @Test
    fun `entries past the retention period go even when nothing new is dictated`() {
        val file = tempFile()
        val store = HistoryManager.HistoryStore(file, FakePrefs())
        val day = 24 * 3600_000L
        val now = 1_800_000_000_000L
        store.append(entry(now - 100 * day, "old"), now = now - 100 * day, maxBytes = 0, maxDays = 0)
        store.append(entry(now - 10 * day, "recent"), now = now - 10 * day, maxBytes = 0, maxDays = 0)

        val tidied = store.tidyIfDue(now = now, maxBytes = 0, maxDays = 90)
        assertEquals(listOf("recent"), tidied?.kept?.map { it.text })
        assertEquals(listOf("recent"), store.load().map { it.text })
        // Not due again right away: no second read or rewrite.
        assertEquals(null, store.tidyIfDue(now = now + 1000, maxBytes = 0, maxDays = 90)?.kept)
        file.parentFile.deleteRecursively()
    }
}

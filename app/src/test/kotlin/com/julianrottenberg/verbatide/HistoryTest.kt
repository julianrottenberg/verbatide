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

        // Cap that fits exactly two equal-sized entries.
        val entries = JSONArray(file.readText())
        val oneSize = entries.getJSONObject(0).toString().length + 2L
        val cap = oneSize * 2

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

        fun order() = JSONArray(file.readText()).let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getLong("ts") } }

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

        // An unparseable file is moved aside by any read.
        file.writeText("{not json")
        assertTrue(store.load().isEmpty())

        val (main, corrupt, temp) = HistoryManager.filesFor(file)
        assertTrue("history file should have been renamed: $corrupt", corrupt.isFile)
        assertFalse(main.isFile)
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
}

package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The backup file's contents and the daily schedule; the network side is in WebDavClientTest. */
class CloudBackupTest {
    private fun entry(
        ts: Long,
        text: String,
        recording: String = "",
    ) = HistoryEntry(ts = ts, text = text, provider = "groq", model = "whisper-large-v3-turbo", recording = recording, durMs = if (recording.isEmpty()) 0 else 4000)

    @Test fun `settings and history round-trip through the backup format`() {
        val settings = """{"backup_version":4,"values":{"stt_language":"de"}}"""
        val history = listOf(entry(2, "zweite"), entry(1, "erste"))
        val payload = CloudBackup.parsePayload(CloudBackup.buildPayload(settings, history, withKeys = true, now = 1234L))
        assertEquals(1234L, payload.created)
        assertTrue(payload.withKeys)
        assertEquals("de", org.json.JSONObject(payload.settingsJson).getJSONObject("values").getString("stt_language"))
        assertEquals(listOf("zweite", "erste"), payload.history.map { it.text })
        assertEquals("groq", payload.history.first().provider)
    }

    @Test fun `something that is not a backup is refused`() {
        assertTrue(runCatching { CloudBackup.parsePayload("""{"format":"other","v":1}""") }.isFailure)
        assertTrue(runCatching { CloudBackup.parsePayload("""{"format":"verbatide-cloud-backup","v":99,"settings":{}}""") }.isFailure)
    }

    @Test fun `history in a backup is the newest that fits, without recordings`() {
        val newestFirst = (10 downTo 1).map { entry(it.toLong(), "x".repeat(1000), recording = "rec-$it") }
        val one = HistoryManager.toBackupJson(listOf(newestFirst[0].copy(recording = "", durMs = 0))).toString().length.toLong()
        val kept = CloudBackup.historyForBackup(newestFirst, capBytes = one * 3 + 10)
        assertEquals(listOf(10L, 9L, 8L), kept.map { it.ts })
        assertTrue(kept.all { it.recording.isEmpty() && it.durMs == 0 })
    }

    @Test fun `the daily backup runs only when on and at most once a day`() {
        val now = 1_800_000_000_000L
        assertFalse(CloudBackup.dueForAuto(FakePrefs(), now))
        val on = FakePrefs(mapOf(CloudBackup.KEY_AUTO to true))
        assertTrue("never backed up yet", CloudBackup.dueForAuto(on, now))
        val recent = FakePrefs(mapOf(CloudBackup.KEY_AUTO to true, "webdav_last_at" to now - 3_600_000L))
        assertFalse(CloudBackup.dueForAuto(recent, now))
        val old = FakePrefs(mapOf(CloudBackup.KEY_AUTO to true, "webdav_last_at" to now - CloudBackup.DAY_MS))
        assertTrue(CloudBackup.dueForAuto(old, now))
    }
}

package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.PendingRecording
import com.julianrottenberg.verbatide.RecordingStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** "Delete all history" must stay deleted, even with a dictation still in flight. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HistoryEpochTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun entry(text: String) = HistoryEntry(ts = System.currentTimeMillis(), text = text, provider = "on-device")

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(20)
    }

    @Before fun agreeToPlainHistory() {
        // No Android Keystore under Robolectric: History is kept unencrypted, which the user agreed to.
        LocalData.allowPlain(ctx)
    }

    @Test fun `an entry started before a clear is not written after it`() {
        val started = HistoryManager.epoch()
        assertTrue(HistoryManager.append(ctx, entry("before"), started))
        HistoryManager.clear(ctx)
        assertFalse(HistoryManager.append(ctx, entry("in flight during the clear"), started))
        assertEquals(0, HistoryManager.count(ctx))
        assertTrue(HistoryManager.append(ctx, entry("after"), HistoryManager.epoch()))
        assertEquals(1, HistoryManager.count(ctx))
    }

    @Test fun `deleting an entry reports a file that cannot be rewritten and keeps the entry`() {
        val e = entry("keep me")
        assertTrue(HistoryManager.append(ctx, e, HistoryManager.epoch()))
        // The rewrite goes through a temp file next to the history file. A
        // non-empty directory in its place makes it fail for any user (a
        // read-only folder would not: CI runs the tests as root).
        val blocker = java.io.File(HistoryManager.historyFile(ctx).path + ".tmp")
        assertTrue(blocker.mkdirs() && java.io.File(blocker, "keep").createNewFile())
        try {
            assertFalse(HistoryManager.removeByTs(ctx, e.ts))
        } finally {
            blocker.deleteRecursively()
        }
        assertEquals(1, HistoryManager.count(ctx))
        assertTrue(HistoryManager.removeByTs(ctx, e.ts))
        assertEquals(0, HistoryManager.count(ctx))
    }

    @Test fun `the kept recording of an entry that is not written is deleted`() {
        AppPrefs.of(ctx).edit().putBoolean(RecordingStore.KEY_KEEP_AUDIO, true).commit()
        val rec = PendingRecording(ctx)
        val started = rec.historyEpoch()
        rec.save(ByteArray(44 + 3200), owner = 1)
        val id = rec.id!!
        assertTrue(RecordingStore.fileFor(ctx, id).isFile)
        HistoryManager.clear(ctx) // the user deletes everything mid-dictation
        rec.record(rec.entry("hello", "on-device", "m", null, 0, 0), started, owner = 1)
        waitFor { !RecordingStore.fileFor(ctx, id).isFile }
        assertFalse("no orphaned audio", RecordingStore.fileFor(ctx, id).isFile)
        assertEquals(0, HistoryManager.count(ctx))
    }

    @Test fun `with history turned off, nothing is written and the audio goes too`() {
        AppPrefs.of(ctx).edit()
            .putBoolean(RecordingStore.KEY_KEEP_AUDIO, true)
            .putBoolean(HistoryManager.KEY_HISTORY_ENABLED, true)
            .commit()
        val rec = PendingRecording(ctx)
        rec.save(ByteArray(44 + 3200), owner = 1)
        val id = rec.id!!
        AppPrefs.of(ctx).edit().putBoolean(HistoryManager.KEY_HISTORY_ENABLED, false).commit()
        rec.record(rec.entry("hello", "on-device", "m", null, 0, 0), rec.historyEpoch(), owner = 1)
        waitFor { !RecordingStore.fileFor(ctx, id).isFile }
        assertFalse(RecordingStore.fileFor(ctx, id).isFile)
    }

    @Test fun `delete all says whether everything is gone`() {
        assertTrue(HistoryManager.append(ctx, entry("kept"), HistoryManager.epoch()))
        val dir = RecordingStore.dir(ctx)
        val wav = java.io.File(dir, "stuck.wav").apply { writeBytes(ByteArray(64)) }
        dir.setWritable(false)
        try {
            org.junit.Assume.assumeTrue("needs a user that file permissions apply to", !dir.canWrite())
            assertFalse("a recording that could not be deleted is reported", HistoryManager.clear(ctx))
            assertTrue(wav.exists())
        } finally {
            dir.setWritable(true)
        }
        assertTrue(HistoryManager.clear(ctx))
        assertFalse(wav.exists())
        assertEquals(0, HistoryManager.count(ctx))
    }
}

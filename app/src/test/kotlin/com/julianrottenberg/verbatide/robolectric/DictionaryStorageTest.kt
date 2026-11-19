package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.DictEntry
import com.julianrottenberg.verbatide.DictionaryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class DictionaryStorageTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun `saved entries round-trip and no temp file is left behind`() {
        assertTrue(DictionaryManager.upsert(ctx, DictEntry(id = 1, pattern = "kubernetes", replacement = "Kubernetes", enabled = true)))
        assertEquals(listOf("kubernetes"), DictionaryManager.load(ctx).map { it.pattern })
        val f = DictionaryManager.file(ctx)
        assertFalse(File(f.parentFile, f.name + ".tmp").exists())
    }

    @Test fun `a damaged file is kept aside, never overwritten by the next edit`() {
        val f = DictionaryManager.file(ctx)
        f.writeText("[{\"id\":1,\"pattern\":\"kubernetes\"") // cut off mid-write
        assertEquals(emptyList<DictEntry>(), DictionaryManager.load(ctx))
        val corrupt = File(f.parentFile, f.name + ".corrupt")
        assertTrue(corrupt.readText().contains("kubernetes"))
        DictionaryManager.upsert(ctx, DictEntry(id = 2, pattern = "grafana", replacement = "Grafana", enabled = true))
        assertTrue("the damaged original survives the next save", corrupt.readText().contains("kubernetes"))
    }

    @Test fun `a save that cannot be written reports failure and keeps the old file`() {
        assertTrue(DictionaryManager.upsert(ctx, DictEntry(id = 1, pattern = "kubernetes", replacement = "", enabled = true)))
        val f = DictionaryManager.file(ctx)
        // A directory where the temp file must go makes the write fail.
        File(f.parentFile, f.name + ".tmp").mkdirs()
        assertFalse(DictionaryManager.upsert(ctx, DictEntry(id = 2, pattern = "grafana", replacement = "", enabled = true)))
        assertEquals(listOf("kubernetes"), DictionaryManager.load(ctx).map { it.pattern })
    }
}

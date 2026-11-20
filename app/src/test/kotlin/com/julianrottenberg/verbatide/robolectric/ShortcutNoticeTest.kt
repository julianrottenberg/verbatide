package com.julianrottenberg.verbatide.robolectric

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.ShortcutNotice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The one-time Home notice about the accessibility button: updates only, and once. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ShortcutNoticeTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = AppPrefs.of(ctx)

    private fun installed(
        first: Long,
        updated: Long,
    ) {
        shadowOf(ctx.packageManager).getInternalMutablePackageInfo(ctx.packageName).apply {
            firstInstallTime = first
            lastUpdateTime = updated
        }
    }

    @Test fun `a new install is not told about a button it never had`() {
        installed(first = 1_000, updated = 1_000)
        // Start-up migrations write settings on a new install too; that must not count as an update.
        prefs.edit().putBoolean(AppPrefs.KEY_USE_LOCAL, true).commit()
        ShortcutNotice.migrate(ctx)
        assertFalse(ShortcutNotice.pending(ctx))
    }

    @Test fun `an update is told once, and a later start does not bring it back`() {
        installed(first = 1_000, updated = 9_000)
        ShortcutNotice.migrate(ctx)
        assertTrue(ShortcutNotice.pending(ctx))

        ShortcutNotice.dismiss(ctx)
        ShortcutNotice.migrate(ctx)
        assertFalse(ShortcutNotice.pending(ctx))
    }
}

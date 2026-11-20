package com.julianrottenberg.verbatide

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.julianrottenberg.verbatide.ui.VerbatideApp
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme

/**
 * The app's only launcher entry. Everything is Compose; navigation, back
 * stack and state restoration live in [VerbatideApp].
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        PostProcessor.migrateLegacyDefaultPrompt(this)
        ShortcutNotice.migrate(this)
        AdvancedSettings.migrate(this)
        // Home and History show what the user dictated; keep it out of the
        // Recents thumbnail (screenshots still work).
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        setContent {
            VerbatideTheme {
                VerbatideApp()
            }
        }
    }
}

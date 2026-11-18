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
        setContent {
            VerbatideTheme {
                VerbatideApp()
            }
        }
    }
}

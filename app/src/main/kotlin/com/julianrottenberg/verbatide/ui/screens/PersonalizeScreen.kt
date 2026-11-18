package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.ToneManager
import com.julianrottenberg.verbatide.VoiceCommands
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import com.julianrottenberg.verbatide.ui.rememberBooleanPref
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick

@Composable
fun PersonalizeScreen(nav: AppNav) {
    val context = LocalContext.current
    val prefs = rememberMainPrefs()
    val tick by rememberPrefsTick(prefs)
    var voiceCommands by rememberBooleanPref(VoiceCommands.KEY_ENABLED, VoiceCommands.DEF_ENABLED)
    // Counts are recomputed on every settings change, so they never go stale.
    val dictionarySummary =
        remember(tick) {
            val n = DictionaryManager.load(context).size
            val on = DictionaryManager.enabled(prefs)
            when {
                n == 0 -> "Teach it names and words it gets wrong"
                !on -> "$n ${if (n == 1) "entry" else "entries"} · off"
                else -> "$n ${if (n == 1) "entry" else "entries"}"
            }
        }
    val tonesSummary =
        remember(tick) {
            val n = ToneManager.mappings(context).size
            if (n == 0) "Set a writing style per app" else "$n ${if (n == 1) "app" else "apps"} with a tone"
        }

    ScreenScaffold(title = "Personalize", onBack = nav::back) {
        settingsGroup(
            title = null,
            key = "personalize",
            rows =
                listOf(
                    { SettingsRow("Dictionary", dictionarySummary, AppIcons.MenuBook, showChevron = true) { nav.open(Routes.DICTIONARY) } },
                    { SettingsRow("App tones", tonesSummary, AppIcons.Palette, showChevron = true) { nav.open(Routes.TONES) } },
                ),
        )
        settingsGroup(
            title = "Voice commands",
            footer =
                "Say \"new line\" or \"new paragraph\" inside a dictation to insert a break. " +
                    "Say only \"delete that\" to remove what Verbatide inserted last. " +
                    "Turn this off if you need to dictate those words literally.",
            rows =
                listOf(
                    {
                        SwitchRow(
                            "Voice commands",
                            if (voiceCommands) "On" else "Off",
                            AppIcons.RecordVoiceOver,
                            checked = voiceCommands,
                        ) { voiceCommands = it }
                    },
                ),
        )
    }
}

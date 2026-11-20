package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.BubbleView
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.R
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
    val resources = LocalResources.current
    val prefs = rememberMainPrefs()
    val tick by rememberPrefsTick(prefs)
    var voiceCommands by rememberBooleanPref(VoiceCommands.KEY_ENABLED, VoiceCommands.DEF_ENABLED)
    var largeBubble by rememberBooleanPref(BubbleView.KEY_LARGE, false)
    var haptics by rememberBooleanPref(AppPrefs.KEY_HAPTICS, true)
    // Counts are recomputed on every settings change, so they never go stale.
    val dictionarySummary =
        remember(tick, context) {
            val n = DictionaryManager.load(context).size
            val on = DictionaryManager.enabled(prefs)
            when {
                n == 0 -> resources.getString(R.string.personalize_dictionary_hint)
                !on -> resources.getQuantityString(R.plurals.personalize_entries_off, n, n)
                else -> resources.getQuantityString(R.plurals.personalize_entries, n, n)
            }
        }
    val tonesSummary =
        remember(tick, context) {
            val n = ToneManager.mappings(context).size
            if (n == 0) {
                resources.getString(R.string.personalize_tones_hint)
            } else {
                resources.getQuantityString(R.plurals.personalize_apps_with_tone, n, n)
            }
        }

    ScreenScaffold(title = stringResource(R.string.personalize_title), onBack = nav::back) {
        settingsGroup(
            title = null,
            key = "personalize",
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SettingsRow(
                            stringResource(R.string.personalize_dictionary),
                            dictionarySummary,
                            AppIcons.MenuBook,
                            showChevron = true,
                        ) { nav.open(Routes.DICTIONARY) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.personalize_tones),
                            tonesSummary,
                            AppIcons.Palette,
                            showChevron = true,
                        ) { nav.open(Routes.TONES) }
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.personalize_voice_title),
            footer = resources.getString(R.string.personalize_voice_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            stringResource(R.string.personalize_voice_row),
                            if (voiceCommands) stringResource(R.string.toggle_on) else stringResource(R.string.toggle_off),
                            AppIcons.RecordVoiceOver,
                            checked = voiceCommands,
                        ) { voiceCommands = it }
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.personalize_bubble_title),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            stringResource(R.string.personalize_bubble_large),
                            stringResource(R.string.personalize_bubble_large_sub),
                            AppIcons.Mic,
                            checked = largeBubble,
                        ) { largeBubble = it }
                    },
                    {
                        SwitchRow(
                            stringResource(R.string.personalize_bubble_haptics),
                            stringResource(R.string.personalize_bubble_haptics_sub),
                            AppIcons.GraphicEq,
                            checked = haptics,
                        ) { haptics = it }
                    },
                ),
        )
    }
}

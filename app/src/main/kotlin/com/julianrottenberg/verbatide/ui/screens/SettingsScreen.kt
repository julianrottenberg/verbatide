package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.runtime.Composable
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup

@Composable
fun SettingsScreen(nav: AppNav) {
    ScreenScaffold(title = "Settings", onBack = null) {
        settingsGroup(
            title = null,
            key = "sections",
            rows =
                listOf(
                    {
                        SettingsRow(
                            "Transcription",
                            "Engine, language, providers and keys",
                            AppIcons.GraphicEq,
                            showChevron = true,
                        ) { nav.open(Routes.TRANSCRIPTION) }
                    },
                    {
                        SettingsRow(
                            "Cleanup",
                            "How much the text is tidied after transcription",
                            AppIcons.AutoFixHigh,
                            showChevron = true,
                        ) { nav.open(Routes.CLEANUP) }
                    },
                    {
                        SettingsRow(
                            "Personalize",
                            "Dictionary, app tones and voice commands",
                            AppIcons.Tune,
                            showChevron = true,
                        ) { nav.open(Routes.PERSONALIZE) }
                    },
                    {
                        SettingsRow(
                            "Privacy & data",
                            "History, recordings, clipboard, export and import",
                            AppIcons.Shield,
                            showChevron = true,
                        ) { nav.open(Routes.PRIVACY) }
                    },
                    {
                        SettingsRow(
                            "Diagnostics",
                            "Logs, benchmark and usage",
                            AppIcons.BugReport,
                            showChevron = true,
                        ) { nav.open(Routes.DIAGNOSTICS) }
                    },
                    {
                        SettingsRow("About", null, AppIcons.Info, showChevron = true) { nav.open(Routes.ABOUT) }
                    },
                ),
        )
    }
}

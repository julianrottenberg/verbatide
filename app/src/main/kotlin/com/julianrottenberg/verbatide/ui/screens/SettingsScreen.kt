package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup

@Composable
fun SettingsScreen(nav: AppNav) {
    ScreenScaffold(title = stringResource(R.string.tab_settings), onBack = null) {
        settingsGroup(
            title = null,
            key = "sections",
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SettingsRow(
                            stringResource(R.string.transcription_title),
                            stringResource(R.string.settings_transcription_sub),
                            AppIcons.GraphicEq,
                            showChevron = true,
                        ) { nav.open(Routes.TRANSCRIPTION) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.cleanup_title),
                            stringResource(R.string.settings_cleanup_sub),
                            AppIcons.AutoFixHigh,
                            showChevron = true,
                        ) { nav.open(Routes.CLEANUP) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.personalize_title),
                            stringResource(R.string.settings_personalize_sub),
                            AppIcons.Tune,
                            showChevron = true,
                        ) { nav.open(Routes.PERSONALIZE) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.settings_privacy),
                            stringResource(R.string.settings_privacy_sub),
                            AppIcons.Shield,
                            showChevron = true,
                        ) { nav.open(Routes.PRIVACY) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.settings_diagnostics),
                            stringResource(R.string.settings_diagnostics_sub),
                            AppIcons.BugReport,
                            showChevron = true,
                        ) { nav.open(Routes.DIAGNOSTICS) }
                    },
                    {
                        SettingsRow(stringResource(R.string.settings_about), null, AppIcons.Info, showChevron = true) { nav.open(Routes.ABOUT) }
                    },
                ),
        )
    }
}

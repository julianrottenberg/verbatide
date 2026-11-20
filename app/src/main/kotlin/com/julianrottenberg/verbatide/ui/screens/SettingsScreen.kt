package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SetupStatus
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.LocalSettingsPane
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.StatusPill
import com.julianrottenberg.verbatide.ui.components.advancedSwitch
import com.julianrottenberg.verbatide.ui.components.rememberShowAdvanced
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(nav: AppNav) {
    // Two panes (wide windows): rows pick the section shown beside the list.
    val pane = LocalSettingsPane.current
    val open: (String) -> Unit = { route -> if (pane != null) pane.select(route) else nav.open(route) }
    val context = LocalContext.current
    val prefs = rememberMainPrefs()
    var advanced by rememberShowAdvanced()
    val tick by rememberPrefsTick(prefs)
    // What is set up right now, read off the main thread and again after any change.
    val status by produceState<SetupStatus?>(null, tick) {
        value = withContext(Dispatchers.IO) {
            SetupStatus.read(context.applicationContext)
        }
    }
    ScreenScaffold(title = stringResource(R.string.tab_settings), onBack = null) {
        status?.let { s ->
            item(key = "summary") { SetupSummary(s) }
        }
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
                            showChevron = pane == null,
                            selected = pane?.selected == Routes.TRANSCRIPTION,
                        ) { open(Routes.TRANSCRIPTION) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.cleanup_title),
                            stringResource(R.string.settings_cleanup_sub),
                            AppIcons.AutoFixHigh,
                            showChevron = pane == null,
                            selected = pane?.selected == Routes.CLEANUP,
                        ) { open(Routes.CLEANUP) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.personalize_title),
                            stringResource(R.string.settings_personalize_sub),
                            AppIcons.Tune,
                            showChevron = pane == null,
                            selected = pane?.selected == Routes.PERSONALIZE,
                        ) { open(Routes.PERSONALIZE) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.settings_privacy),
                            stringResource(R.string.settings_privacy_sub),
                            AppIcons.Shield,
                            showChevron = pane == null,
                            selected = pane?.selected == Routes.PRIVACY,
                        ) { open(Routes.PRIVACY) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.settings_diagnostics),
                            stringResource(R.string.settings_diagnostics_sub),
                            AppIcons.BugReport,
                            showChevron = pane == null,
                            selected = pane?.selected == Routes.DIAGNOSTICS,
                        ) { open(Routes.DIAGNOSTICS) }
                    },
                    {
                        SettingsRow(stringResource(R.string.settings_about), null, AppIcons.Info, showChevron = pane == null, selected = pane?.selected == Routes.ABOUT) { open(Routes.ABOUT) }
                    },
                ),
        )
        advancedSwitch(advanced) { advanced = it }
    }
}

/** The current setup at a glance, above the sections that change it. */
@Composable
private fun SetupSummary(s: SetupStatus) {
    val context = LocalContext.current
    val ext = VerbatideThemeExt.colors
    val historyOn = HistoryManager.enabled(AppPrefs.of(context))
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.settings_summary_title),
                style = MaterialTheme.typography.titleMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val surface = MaterialTheme.colorScheme.surfaceContainerLowest
                val onSurface = MaterialTheme.colorScheme.onSurface
                StatusPill(
                    s.engineSummary(context),
                    if (s.engineReady) surface else ext.warningContainer,
                    if (s.engineReady) onSurface else ext.onWarningContainer,
                    icon = if (s.useLocal) AppIcons.PhoneAndroid else AppIcons.Cloud,
                )
                val cleanupNeedsKey = s.cleanupOn && !s.cleanupReady
                StatusPill(
                    when {
                        !s.cleanupOn -> stringResource(R.string.home_cleanup_off)
                        !s.cleanupReady -> stringResource(R.string.home_cleanup_no_key)
                        else -> stringResource(R.string.home_cleanup_level, stringResource(s.cleanupLevel.titleRes))
                    },
                    if (cleanupNeedsKey) ext.warningContainer else surface,
                    if (cleanupNeedsKey) ext.onWarningContainer else onSurface,
                    icon = if (cleanupNeedsKey) AppIcons.Warning else AppIcons.AutoFixHigh,
                )
                StatusPill(
                    if (historyOn) stringResource(R.string.settings_summary_history_on) else stringResource(R.string.settings_summary_history_off),
                    surface,
                    onSurface,
                    icon = AppIcons.History,
                )
            }
        }
    }
}

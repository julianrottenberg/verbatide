package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.SetupStatus
import com.julianrottenberg.verbatide.ShortcutNotice
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.StatusPill
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(nav: AppNav) {
    val context = LocalContext.current
    // Permission and service state change outside the app (system settings),
    // so everything is re-read every time the screen resumes.
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    val status by produceState<SetupStatus?>(null, resumes) {
        value = withContext(Dispatchers.IO) { SetupStatus.read(context.applicationContext) }
    }
    val last by produceState<HistoryEntry?>(null, resumes) {
        value = withContext(Dispatchers.IO) { HistoryManager.latest(context.applicationContext) }
    }

    // Guided cloud setup: pick a service, paste its key, the key is checked,
    // and dictation switches to that service. The same key dialog and checks
    // as Settings › Transcription.
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // The speech-model download is started from the checklist here and shown
    // there; it is the same download the model list shows.
    val downloads: TranscriptionViewModel = viewModel()
    LaunchedEffect(downloads) { downloads.messages.collect { snackbar.showSnackbar(it) } }
    val installed by downloads.installed.collectAsStateWithLifecycle()
    LaunchedEffect(installed) { if (installed.isNotEmpty()) resumes++ }
    // Set once the checklist was on screen, so that finishing it moves the
    // cursor into "Try it here": the obvious next thing to do.
    var sawSetup by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(status?.ready) { if (status?.ready == false) sawSetup = true }
    val cloud = rememberProviderSettingsState(ProviderConfig.Purpose.STT) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    var pickCloud by rememberSaveable { mutableStateOf(false) }
    cloud.onKeyChecked = { p, check ->
        // A rejected key or an empty account does not switch anything; the
        // message says why and step 3 stays open.
        scope.launch {
            val switched = withContext(Dispatchers.IO) { ProviderConfig.useCloudAfterKeyCheck(AppPrefs.of(context.applicationContext), p, check) }
            if (switched) resumes++
        }
    }
    ProviderSettingsDialogs(cloud)
    if (pickCloud) {
        CloudPickerDialog(
            onPick = { p ->
                pickCloud = false
                cloud.dialog = ProviderDialog.Key(p)
            },
            onOtherOptions = {
                pickCloud = false
                nav.open(Routes.TRANSCRIPTION)
            },
            onDismiss = { pickCloud = false },
        )
    }

    ScreenScaffold(
        title = stringResource(R.string.app_name),
        onBack = null,
        snackbarHostState = snackbar,
        // Wide windows: setup or the try-out on the left, history and tips on the right.
        secondary = {
            status?.let { s ->
                last?.let { entry -> item(key = "last") { LastDictationCard(entry, context, nav) } }
                item(key = "tips") { TipsCard(s) }
            }
        },
    ) {
        val s = status
        if (s == null) return@ScreenScaffold
        if (s.keysNeedReentry) {
            item(key = "keys-reentry") {
                KeysReentryCard(
                    onOpen = { nav.open(Routes.TRANSCRIPTION) },
                    onDismiss = {
                        SecurePrefs.dismissKeysNeedReentry(context.applicationContext)
                        resumes++
                    },
                )
            }
        }
        if (s.historyLocked) {
            item(key = "history-locked") {
                HistoryLockedCard(
                    onDismiss = {
                        LocalData.dismissLockedNotice(context.applicationContext)
                        resumes++
                    },
                )
            }
        }
        if (s.historyNeedsConsent) {
            item(key = "history-plain") {
                HistoryPlainCard(
                    onAllow = {
                        LocalData.allowPlain(context.applicationContext)
                        resumes++
                    },
                    onTurnOff = {
                        AppPrefs.of(context.applicationContext).edit().putBoolean(HistoryManager.KEY_HISTORY_ENABLED, false).apply()
                        resumes++
                    },
                )
            }
        }
        if (s.shortcutChanged) {
            item(key = "shortcut-changed") {
                ShortcutChangedCard(
                    onOpen = { context.startActivity(SetupStatus.accessibilitySettingsIntent(context)) },
                    onDismiss = {
                        ShortcutNotice.dismiss(context.applicationContext)
                        resumes++
                    },
                )
            }
        }
        item(key = "status") {
            if (s.ready) ReadyCard(s, nav) else SetupCard(s, nav, downloads, onChanged = { resumes++ }, onCloud = { pickCloud = true })
        }
        if (s.ready) {
            item(key = "try") { TryItCard(focusOnShow = sawSetup, onFocused = { sawSetup = false }) }
        }
    }
}

@Composable
private fun ReadyCard(
    s: SetupStatus,
    nav: AppNav,
) {
    val context = LocalContext.current
    val ext = VerbatideThemeExt.colors
    // The app's one saturated surface: the brand Tide in light; in dark the
    // deep Tide container, so it stays the strongest card without glaring.
    // The bubble's level ring is echoed as quiet concentric arcs in the
    // corner: decoration only, drawn behind the content, no semantics.
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val panel = if (dark) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.primary
    val onPanel = if (dark) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onPrimary
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = panel,
        contentColor = onPanel,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(
            Modifier
                .drawBehind {
                    val c = Offset(size.width - 28.dp.toPx(), 28.dp.toPx())
                    for (i in 1..4) {
                        drawCircle(
                            color = onPanel.copy(alpha = 0.16f - i * 0.03f),
                            radius = (28 + i * 26).dp.toPx(),
                            center = c,
                            style = Stroke(width = (10 - i * 2).dp.toPx()),
                        )
                    }
                }.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(56.dp).background(onPanel, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.Mic, contentDescription = null, tint = panel, modifier = Modifier.size(28.dp))
            }
            Text(
                stringResource(R.string.home_ready_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(top = 4.dp).semantics { heading() },
            )
            Text(
                stringResource(R.string.home_ready_body),
                style = MaterialTheme.typography.bodyLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(
                    s.engineSummary(context),
                    MaterialTheme.colorScheme.surfaceContainerLowest,
                    MaterialTheme.colorScheme.onSurface,
                    icon = if (s.useLocal) AppIcons.PhoneAndroid else AppIcons.Cloud,
                )
                val cleanup =
                    when {
                        !s.cleanupOn -> stringResource(R.string.home_cleanup_off)
                        !s.cleanupReady -> stringResource(R.string.home_cleanup_no_key)
                        else -> stringResource(R.string.home_cleanup_level, stringResource(s.cleanupLevel.titleRes))
                    }
                StatusPill(
                    cleanup,
                    if (s.cleanupOn && !s.cleanupReady) ext.warningContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
                    if (s.cleanupOn && !s.cleanupReady) ext.onWarningContainer else MaterialTheme.colorScheme.onSurface,
                    icon = if (s.cleanupOn && !s.cleanupReady) AppIcons.Warning else AppIcons.AutoFixHigh,
                )
                // History is on by default; saying so here means it is seen
                // before the first dictation, not discovered afterwards.
                StatusPill(
                    when {
                        !s.historyOn -> stringResource(R.string.settings_summary_history_off)
                        s.historyDays == 0 -> stringResource(R.string.summary_history_forever)
                        else -> pluralStringResource(R.plurals.summary_history_days, s.historyDays, s.historyDays)
                    },
                    MaterialTheme.colorScheme.surfaceContainerLowest,
                    MaterialTheme.colorScheme.onSurface,
                    icon = AppIcons.History,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val colors = ButtonDefaults.outlinedButtonColors(contentColor = onPanel)
                val border = BorderStroke(1.dp, onPanel.copy(alpha = 0.6f))
                OutlinedButton(onClick = { nav.open(Routes.TRANSCRIPTION) }, colors = colors, border = border) {
                    Text(stringResource(R.string.transcription_title))
                }
                OutlinedButton(onClick = { nav.open(Routes.CLEANUP) }, colors = colors, border = border) {
                    Text(stringResource(R.string.cleanup_title))
                }
            }
        }
    }
}

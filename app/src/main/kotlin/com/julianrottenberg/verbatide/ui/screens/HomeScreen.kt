package com.julianrottenberg.verbatide.ui.screens

import android.Manifest
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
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
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.QuotaChecker
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.SensitiveClip
import com.julianrottenberg.verbatide.SetupStatus
import com.julianrottenberg.verbatide.recommendedModel
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.RadioRow
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsPanel
import com.julianrottenberg.verbatide.ui.components.StatusPill
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt
import java.util.Locale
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

/**
 * The last step of setup and the first real use of the app. When setup has
 * just been finished here, the field takes focus, which brings up the
 * keyboard and, with the service on, the round dictation button.
 */
@Composable
private fun TryItCard(
    focusOnShow: Boolean,
    onFocused: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(focusOnShow) {
        if (focusOnShow) {
            runCatching { focus.requestFocus() }
            onFocused()
        }
    }
    Column(Modifier.padding(top = 24.dp)) {
        SectionTitle(stringResource(R.string.home_try_title))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text(stringResource(R.string.home_try_placeholder)) },
            minLines = 3,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
    }
}

@Composable
private fun LastDictationCard(
    entry: HistoryEntry,
    context: Context,
    nav: AppNav,
) {
    Column(Modifier.padding(top = 24.dp)) {
        SectionTitle(stringResource(R.string.home_last_title))
        SettingsPanel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.text, style = MaterialTheme.typography.bodyLarge, maxLines = 4)
                Text(
                    rememberAgeText(entry.ts),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = {
                        SensitiveClip.copy(context, entry.text)
                    }) {
                        Icon(AppIcons.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_copy))
                    }
                    TextButton(onClick = { nav.openTab(Routes.HISTORY) }) { Text(stringResource(R.string.home_all_history)) }
                }
            }
        }
    }
}

/** Relative age of a dictation, built from resources so it follows the app language. */
@Composable
private fun rememberAgeText(ts: Long): String {
    val seconds = ((System.currentTimeMillis() - ts) / 1000).coerceAtLeast(0)
    return when {
        seconds < 60 -> stringResource(R.string.home_age_seconds, seconds)
        seconds < 3600 -> stringResource(R.string.home_age_minutes, seconds / 60)
        seconds < 86_400 -> stringResource(R.string.home_age_hours, seconds / 3600)
        else -> stringResource(R.string.home_age_days, seconds / 86_400)
    }
}

@Composable
private fun TipsCard(s: SetupStatus) {
    Column(Modifier.padding(top = 24.dp)) {
        SectionTitle(stringResource(R.string.home_tips_title))
        SettingsPanel {
            Tip(
                AppIcons.Bolt,
                stringResource(R.string.home_tip_tile_title),
                stringResource(R.string.home_tip_tile_body),
            )
            Tip(
                AppIcons.Accessibility,
                stringResource(R.string.home_tip_shortcut_title),
                stringResource(R.string.home_tip_shortcut_body),
            )
            Tip(
                AppIcons.RecordVoiceOver,
                stringResource(R.string.home_tip_voice_title),
                stringResource(R.string.home_tip_voice_body),
            )
        }
    }
}

@Composable
private fun Tip(
    icon: ImageVector,
    title: String,
    body: String,
) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = 8.dp, bottom = 8.dp).semantics { heading() },
    )
}

/**
 * Once, when the key that protects stored history is gone (a reset keystore, app
 * data restored onto another phone): the old file is set aside unread, so say
 * so instead of letting History look empty without a reason.
 */
@Composable
private fun HistoryLockedCard(onDismiss: () -> Unit) {
    val ext = VerbatideThemeExt.colors
    Surface(
        color = ext.warningContainer,
        contentColor = ext.onWarningContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_history_locked_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_history_locked_body), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_history_locked_dismiss)) }
            }
        }
    }
}

/**
 * Shown while [SecurePrefs.KEY_KEYS_NEED_REENTRY] is set: keys saved by a
 * version before 0.12 were in the deprecated key store and could not be carried
 * over, so the next cloud dictation would fail without a reason. Dismissing
 * clears the flag; "Add keys" opens Settings › Transcription.
 */
@Composable
private fun KeysReentryCard(
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = VerbatideThemeExt.colors
    Surface(
        color = ext.warningContainer,
        contentColor = ext.onWarningContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_keys_reentry_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_keys_reentry_body), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpen) { Text(stringResource(R.string.home_keys_reentry_open)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_keys_reentry_dismiss)) }
            }
        }
    }
}

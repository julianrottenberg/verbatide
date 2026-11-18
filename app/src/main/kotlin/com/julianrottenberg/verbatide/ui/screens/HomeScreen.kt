package com.julianrottenberg.verbatide.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.SetupStatus
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsPanel
import com.julianrottenberg.verbatide.ui.components.StatusPill
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt
import kotlinx.coroutines.Dispatchers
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
        value = withContext(Dispatchers.IO) { HistoryManager.load(context.applicationContext).firstOrNull { it.text.isNotBlank() } }
    }

    ScreenScaffold(title = "Verbatide", onBack = null) {
        val s = status
        if (s == null) return@ScreenScaffold
        item(key = "status") {
            if (s.ready) ReadyCard(s, nav) else SetupCard(s, nav, onChanged = { resumes++ })
        }
        if (s.ready) {
            item(key = "try") { TryItCard() }
        }
        last?.let { entry ->
            item(key = "last") { LastDictationCard(entry, context, nav) }
        }
        item(key = "tips") { TipsCard(s) }
    }
}

@Composable
private fun ReadyCard(
    s: SetupStatus,
    nav: AppNav,
) {
    val ext = VerbatideThemeExt.colors
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Mic, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
                }
                Spacer(Modifier.width(16.dp))
                Text("Ready to dictate", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            }
            Text(
                "Tap any text field, then tap the round button that appears. Speak, and tap it again. " +
                    "Your words are typed where you were.",
                style = MaterialTheme.typography.bodyLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(
                    s.engineSummary,
                    MaterialTheme.colorScheme.surfaceContainerLowest,
                    MaterialTheme.colorScheme.onSurface,
                    if (s.useLocal) AppIcons.PhoneAndroid else AppIcons.Cloud,
                )
                val cleanup =
                    when {
                        !s.cleanupOn -> "Cleanup off"
                        !s.cleanupReady -> "Cleanup: no API key"
                        else -> "Cleanup: ${s.cleanupLevel.title}"
                    }
                StatusPill(
                    cleanup,
                    if (s.cleanupOn && !s.cleanupReady) ext.warningContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
                    if (s.cleanupOn && !s.cleanupReady) ext.onWarningContainer else MaterialTheme.colorScheme.onSurface,
                    if (s.cleanupOn && !s.cleanupReady) AppIcons.Warning else AppIcons.AutoFixHigh,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { nav.open(Routes.TRANSCRIPTION) }) { Text("Transcription") }
                TextButton(onClick = { nav.open(Routes.CLEANUP) }) { Text("Cleanup") }
            }
        }
    }
}

@Composable
private fun SetupCard(
    s: SetupStatus,
    nav: AppNav,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var micAsked by rememberSaveable { mutableStateOf(false) }
    val micLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            micAsked = true
            onChanged()
        }
    // After a denial the system stops showing the dialog; the only way left
    // is the app's settings page, so the button changes to say so.
    val micBlocked =
        micAsked && !s.micGranted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
    var showRestrictedHelp by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Three steps and you can dictate into any app.",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        SettingsPanel {
            ChecklistRow(
                number = 1,
                done = s.micGranted,
                title = "Allow the microphone",
                body =
                    when {
                        s.micGranted -> "Allowed"
                        micBlocked -> "Android won't ask again. Allow it under Permissions › Microphone in app info."
                        else -> "Verbatide only records while you dictate."
                    },
                action = if (micBlocked) "Open app info" else "Allow",
            ) {
                if (micBlocked) context.startActivity(SetupStatus.appDetailsIntent(context)) else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            ChecklistRow(
                number = 2,
                done = s.serviceOn,
                title = "Turn on the dictation service",
                body =
                    if (s.serviceOn) {
                        "On"
                    } else {
                        "In the list, open Verbatide and switch it on. It's an accessibility service because that's how Android lets an app type into other apps."
                    },
                action = "Open settings",
                secondary =
                    if (!s.serviceOn && SetupStatus.restrictedSettingsApply) {
                        { TextButton(onClick = { showRestrictedHelp = !showRestrictedHelp }) { Text(if (showRestrictedHelp) "Hide help" else "Switch greyed out?") } }
                    } else {
                        null
                    },
            ) { context.startActivity(SetupStatus.accessibilitySettingsIntent(context)) }
            AnimatedVisibility(visible = (showRestrictedHelp || s.sideloaded) && !s.serviceOn && SetupStatus.restrictedSettingsApply) {
                RestrictedSettingsHelp(context)
            }
            ChecklistRow(
                number = 3,
                done = s.engineReady,
                title = "Choose how to transcribe",
                body =
                    when {
                        s.engineReady -> s.engineSummary
                        s.useLocal -> "Download an on-device model (about 100 MB). Private and works offline."
                        else -> "Add an API key for a cloud provider."
                    },
                action = "Set up",
            ) { nav.open(Routes.TRANSCRIPTION) }
        }
    }
}

@Composable
private fun RestrictedSettingsHelp(context: Context) {
    Column(
        Modifier
            .padding(start = 72.dp, end = 16.dp, bottom = 16.dp)
            .background(VerbatideThemeExt.colors.warningContainer, MaterialTheme.shapes.medium)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Installed from outside a store?",
            style = MaterialTheme.typography.titleSmall,
            color = VerbatideThemeExt.colors.onWarningContainer,
        )
        Text(
            "Android blocks accessibility for apps installed from a browser or file manager until you allow it:\n" +
                "1. Try to switch Verbatide on once (you'll see \"Restricted setting\").\n" +
                "2. Open app info, tap ⋮ in the top corner, choose \"Allow restricted settings\" and confirm.\n" +
                "3. Come back and switch Verbatide on.",
            style = MaterialTheme.typography.bodyMedium,
            color = VerbatideThemeExt.colors.onWarningContainer,
        )
        FilledTonalButton(onClick = { context.startActivity(SetupStatus.appDetailsIntent(context)) }) { Text("Open app info") }
    }
}

@Composable
private fun ChecklistRow(
    number: Int,
    done: Boolean,
    title: String,
    body: String,
    action: String,
    secondary: (@Composable () -> Unit)? = null,
    onAction: () -> Unit,
) {
    val ext = VerbatideThemeExt.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .background(if (done) ext.successContainer else MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (done) {
                Icon(AppIcons.Check, contentDescription = "Done", tint = ext.onSuccessContainer)
            } else {
                Text("$number", style = MaterialTheme.typography.titleMedium)
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!done) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onAction, modifier = Modifier.padding(top = 8.dp)) { Text(action) }
                    if (secondary != null) {
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.padding(top = 8.dp)) { secondary() }
                    }
                }
            }
        }
    }
}

@Composable
private fun TryItCard() {
    var text by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(top = 24.dp)) {
        SectionTitle("Try it here")
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Tap here, then tap the round button and speak") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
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
        SectionTitle("Last dictation")
        SettingsPanel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.text, style = MaterialTheme.typography.bodyLarge, maxLines = 4)
                Text(
                    HistoryEntry.age(entry.ts),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Verbatide dictation", entry.text))
                    }) {
                        Icon(AppIcons.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Copy")
                    }
                    TextButton(onClick = { nav.openTab(Routes.HISTORY) }) { Text("All history") }
                }
            }
        }
    }
}

@Composable
private fun TipsCard(s: SetupStatus) {
    Column(Modifier.padding(top = 24.dp)) {
        SectionTitle("Other ways to start")
        SettingsPanel {
            Tip(AppIcons.Bolt, "Quick Settings tile", "Add \"Dictate\" to your Quick Settings to start and stop without the bubble.")
            Tip(AppIcons.Accessibility, "Accessibility shortcut", "Assign Verbatide to the accessibility button or volume-key shortcut in accessibility settings.")
            Tip(AppIcons.RecordVoiceOver, "Voice commands", "Say \"new paragraph\" while dictating, or only \"delete that\" to undo the last dictation.")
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

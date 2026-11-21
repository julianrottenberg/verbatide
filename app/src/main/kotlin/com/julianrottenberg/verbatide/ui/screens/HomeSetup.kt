package com.julianrottenberg.verbatide.ui.screens

import android.Manifest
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.julianrottenberg.verbatide.MODEL_CATALOG
import com.julianrottenberg.verbatide.Model
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SetupStatus
import com.julianrottenberg.verbatide.recommendedModel
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.RadioRow
import com.julianrottenberg.verbatide.ui.components.SettingsPanel
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt
import java.util.Locale

/**
 * The first-run checklist. Getting the speech model comes first, and it is
 * one tap: the recommended model for the phone's language starts downloading
 * (asking first only on a metered connection), and the download goes on in a
 * foreground service while the user allows the microphone and turns on the
 * dictation service. Its progress shows in the step itself.
 */
@Composable
internal fun SetupCard(
    s: SetupStatus,
    nav: AppNav,
    downloads: TranscriptionViewModel,
    onChanged: () -> Unit,
    onCloud: () -> Unit,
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
            stringResource(R.string.home_setup_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        SettingsPanel {
            EngineStep(s, nav, downloads, onCloud)
            ChecklistRow(
                number = 2,
                done = s.micGranted,
                title = stringResource(R.string.home_setup_mic_title),
                body =
                    when {
                        s.micGranted -> stringResource(R.string.home_setup_mic_allowed)
                        micBlocked -> stringResource(R.string.home_setup_mic_blocked)
                        else -> stringResource(R.string.home_setup_mic_body)
                    },
                action = if (micBlocked) stringResource(R.string.home_setup_open_app_info) else stringResource(R.string.home_setup_allow),
            ) {
                if (micBlocked) context.startActivity(SetupStatus.appDetailsIntent(context)) else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            ChecklistRow(
                number = 3,
                done = s.serviceOn,
                title = stringResource(R.string.home_setup_service_title),
                body =
                    if (s.serviceOn) {
                        stringResource(R.string.toggle_on)
                    } else {
                        stringResource(R.string.home_setup_service_body)
                    },
                action = stringResource(R.string.home_setup_open_settings),
                secondary =
                    if (!s.serviceOn && SetupStatus.restrictedSettingsApply) {
                        {
                            TextButton(onClick = { showRestrictedHelp = !showRestrictedHelp }) {
                                Text(if (showRestrictedHelp) stringResource(R.string.home_setup_restricted_hide) else stringResource(R.string.home_setup_restricted_show))
                            }
                        }
                    } else {
                        null
                    },
            ) { context.startActivity(SetupStatus.accessibilitySettingsIntent(context)) }
            // Collapsed until asked for; the "Switch greyed out?" button next
            // to the service step opens it.
            AnimatedVisibility(visible = showRestrictedHelp && !s.serviceOn && SetupStatus.restrictedSettingsApply) {
                RestrictedSettingsHelp(context)
            }
        }
    }
}

/**
 * Step 1. On the phone and no model yet: one Download button for the model
 * that fits the phone's language, then its progress, cancel and retry in
 * place. A model started elsewhere (the model list) shows here too. Cloud
 * instead: pick a service and paste a key.
 */
@Composable
private fun EngineStep(
    s: SetupStatus,
    nav: AppNav,
    vm: TranscriptionViewModel,
    onCloud: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val flow = rememberModelDownloadFlow(vm)
    val progress by vm.progress.collectAsStateWithLifecycle()
    val offerModel = s.useLocal && !s.engineReady
    val rec = remember { recommendedModel(Locale.getDefault().language) }
    // The model on its way, whichever screen started it; a failed one only when it is the recommended.
    val running = MODEL_CATALOG.firstOrNull { progress[it.archive].let { p -> p is ModelProgress.Downloading || p == ModelProgress.Extracting } }
    val shown: Model = running ?: rec
    val state = progress[shown.archive]
    val failed = state as? ModelProgress.Failed
    val working = offerModel && running != null
    val percent = ((state as? ModelProgress.Downloading)?.fraction ?: 0f)

    ChecklistRow(
        number = 1,
        done = s.engineReady,
        title = if (offerModel) stringResource(R.string.home_setup_model_title) else stringResource(R.string.home_setup_engine_title),
        body =
            when {
                s.engineReady -> s.engineSummary(context)
                working && state is ModelProgress.Downloading ->
                    stringResource(R.string.home_setup_model_downloading, shown.name, (percent * 100).toInt())
                working -> stringResource(R.string.home_setup_model_extracting, shown.name)
                failed != null && offerModel -> stringResource(R.string.transcription_status_error, failed.message)
                offerModel ->
                    stringResource(R.string.home_setup_engine_recommended, rec.name, rec.sizeMb) +
                        // The European model is a large first download: say so before the tap.
                        if (rec.sizeMb > 300) " " + stringResource(R.string.home_setup_engine_large) else ""
                else -> stringResource(R.string.home_setup_engine_cloud)
            },
        progress =
            if (working) {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (state is ModelProgress.Downloading) {
                            LinearProgressIndicator(
                                progress = { state.fraction },
                                modifier =
                                    Modifier.fillMaxWidth().semantics {
                                        contentDescription = resources.getString(R.string.transcription_downloading_cd, shown.name, (state.fraction * 100).toInt())
                                    },
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier =
                                    Modifier.fillMaxWidth().semantics {
                                        contentDescription = resources.getString(R.string.transcription_extracting_cd, shown.name)
                                    },
                            )
                        }
                        Text(
                            stringResource(R.string.home_setup_model_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                null
            },
        action =
            when {
                working -> null
                failed != null && offerModel -> stringResource(R.string.transcription_retry)
                offerModel -> stringResource(R.string.transcription_download)
                else -> stringResource(R.string.home_setup_cloud_button)
            },
        secondary = {
            when {
                working && state is ModelProgress.Downloading ->
                    TextButton(onClick = { vm.cancel(shown) }) { Text(stringResource(R.string.transcription_cancel_download)) }
                working -> Unit
                else -> {
                    if (offerModel) TextButton(onClick = onCloud) { Text(stringResource(R.string.home_setup_cloud_button)) }
                    TextButton(onClick = { nav.open(Routes.TRANSCRIPTION) }) { Text(stringResource(R.string.home_setup_engine_other)) }
                }
            }
        },
    ) {
        // Never without a tap; asks only on a metered connection.
        if (offerModel) flow.request(rec, alwaysAsk = false) else onCloud()
    }
}

@Composable
private fun RestrictedSettingsHelp(context: Context) {
    Column(
        Modifier
            .padding(start = 72.dp, end = 16.dp, bottom = 16.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.medium)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.home_restricted_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            stringResource(R.string.home_restricted_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FilledTonalButton(onClick = { context.startActivity(SetupStatus.appDetailsIntent(context)) }) {
            Text(stringResource(R.string.home_setup_open_app_info))
        }
    }
}

/** The start padding inside a [TextButton] (ButtonDefaults.TextButtonContentPadding). */
private val TEXT_BUTTON_INSET = 12.dp

@Composable
private fun ChecklistRow(
    number: Int,
    done: Boolean,
    title: String,
    body: String,
    action: String?,
    secondary: (@Composable () -> Unit)? = null,
    progress: (@Composable () -> Unit)? = null,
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
                Icon(AppIcons.Check, contentDescription = stringResource(R.string.state_done), tint = ext.onSuccessContainer)
            } else {
                Text("$number", style = MaterialTheme.typography.titleMedium)
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!done) {
                progress?.let { Box(Modifier.padding(top = 4.dp)) { it() } }
                if (action != null) Button(onClick = onAction, modifier = Modifier.padding(top = 8.dp)) { Text(action) }
                // The text buttons get a line of their own, moved left by their
                // inner padding so their words line up with the body text. A
                // long translation or a large font wraps them onto further lines
                // that start at the same edge.
                if (secondary != null) {
                    FlowRow(
                        modifier = Modifier.offset(x = -TEXT_BUTTON_INSET),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) { secondary() }
                }
            }
        }
    }
}

/**
 * First step of the guided cloud setup: which service. The next step is the
 * key dialog from provider settings, which saves and checks the key.
 */
@Composable
internal fun CloudPickerDialog(
    onPick: (Provider) -> Unit,
    onOtherOptions: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Custom needs an address and a model first, so it stays in settings.
    val providers = remember { ProviderConfig.sttProviders.filter { it != Provider.CUSTOM } }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cloud_pick_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.cloud_pick_body), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                providers.forEach { p ->
                    RadioRow(
                        title = p.displayName,
                        subtitle = ProviderConfig.defaultsFor(p).sttModel.takeIf { it.isNotBlank() },
                        selected = picked == p.name,
                        onSelect = { picked = p.name },
                    )
                }
                val uriHandler = LocalUriHandler.current
                picked?.let { name ->
                    val p = Provider.valueOf(name)
                    ProviderConfig.keysPage(p)?.let { url ->
                        TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                            Icon(AppIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.cloud_pick_get_key, p.displayName))
                        }
                    }
                }
                TextButton(onClick = onOtherOptions) { Text(stringResource(R.string.cloud_pick_custom)) }
            }
        },
        confirmButton = {
            TextButton(onClick = { picked?.let { onPick(Provider.valueOf(it)) } }, enabled = picked != null) {
                Text(stringResource(R.string.cloud_pick_next))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

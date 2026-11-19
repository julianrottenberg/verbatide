package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.LocalEngine
import com.julianrottenberg.verbatide.MODEL_CATALOG
import com.julianrottenberg.verbatide.Model
import com.julianrottenberg.verbatide.ProviderConfig.Purpose
import com.julianrottenberg.verbatide.WhisperAccessibilityService
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ChoiceDialog
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.RadioRow
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.TextFieldDialog
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import com.julianrottenberg.verbatide.ui.rememberBooleanPref
import com.julianrottenberg.verbatide.ui.rememberStringPref
import kotlinx.coroutines.launch

private const val CUSTOM_LANGUAGE = "custom"

@Composable
fun TranscriptionScreen(
    nav: AppNav,
    vm: TranscriptionViewModel = viewModel(),
) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val onMessage: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    LaunchedEffect(vm) { vm.messages.collect { onMessage(it) } }

    var useLocal by rememberBooleanPref("use_local", true)
    var modelName by rememberStringPref("model_name", "")
    var cloudFallback by rememberBooleanPref(WhisperAccessibilityService.KEY_LOCAL_CLOUD_FALLBACK, false)
    var language by rememberStringPref("stt_language", "auto")

    val installed by vm.installed.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val busy = progress.values.any { it !is ModelProgress.Failed }

    var confirmDownload by remember { mutableStateOf<Model?>(null) }
    var confirmDelete by remember { mutableStateOf<Model?>(null) }
    var languageDialog by remember { mutableStateOf(false) }
    var customLanguageDialog by remember { mutableStateOf(false) }

    val providers = rememberProviderSettingsState(Purpose.STT, onMessage)
    ProviderSettingsDialogs(providers)

    confirmDownload?.let { m ->
        val metered = remember(m) { isActiveNetworkMetered(context) }
        ConfirmDialog(
            title = "Download ${m.name}?",
            text =
                "${m.sizeMb} MB. " +
                    if (metered) {
                        "You are on a metered connection, so this uses your mobile data. Wait for Wi-Fi if you can."
                    } else {
                        "Use Wi-Fi if you can."
                    },
            confirmLabel = "Download",
            destructive = false,
            icon = AppIcons.Download,
            onConfirm = { vm.download(m) },
            onDismiss = { confirmDownload = null },
        )
    }
    confirmDelete?.let { m ->
        ConfirmDialog(
            title = "Delete ${m.name}?",
            text = "This frees ${m.sizeMb} MB. You can download it again later.",
            confirmLabel = "Delete model",
            destructive = true,
            onConfirm = { vm.delete(m) },
            onDismiss = { confirmDelete = null },
        )
    }
    if (languageDialog) {
        val knownCodes = SettingsLogic.languages.map { it.code }
        val options = SettingsLogic.languages.map { it.code } + CUSTOM_LANGUAGE
        ChoiceDialog(
            title = "Language",
            options = options,
            selected = if (language in knownCodes) language else CUSTOM_LANGUAGE,
            label = { c -> if (c == CUSTOM_LANGUAGE) "Other language code…" else SettingsLogic.languageLabel(c) },
            onSelect = { c ->
                if (c == CUSTOM_LANGUAGE) {
                    customLanguageDialog = true
                } else {
                    language = c
                    if (useLocal) LocalEngine.reloadAsync(context)
                }
            },
            onDismiss = { languageDialog = false },
        )
    }
    if (customLanguageDialog) {
        TextFieldDialog(
            title = "Other language code",
            initial = if (language == "auto") "" else language,
            label = "Language code",
            placeholder = "ISO 639-1 code, for example uk",
            validate = { if (SettingsLogic.normalizeLanguageCode(it) == null) "Use two or three letters, like uk" else null },
            onSave = { raw ->
                SettingsLogic.normalizeLanguageCode(raw)?.let {
                    language = it
                    if (useLocal) LocalEngine.reloadAsync(context)
                }
            },
            onDismiss = { customLanguageDialog = false },
        )
    }

    ScreenScaffold(title = "Transcription", onBack = nav::back, snackbarHostState = snackbar) {
        settingsGroup(
            title = "Engine",
            rows =
                listOf(
                    {
                        RadioRow(
                            "On this phone",
                            "Private, works offline, needs a one-time model download",
                            selected = useLocal,
                        ) { useLocal = true }
                    },
                    {
                        RadioRow(
                            "Cloud provider",
                            "Usually faster and more accurate, sends audio to the provider you choose",
                            selected = !useLocal,
                        ) { useLocal = false }
                    },
                ),
        )

        if (useLocal) {
            settingsGroup(
                title = "On-device model",
                key = "models",
                footer =
                    if (installed.isEmpty()) {
                        "No model is installed yet. Download one to dictate on this phone."
                    } else {
                        "Tap an installed model to use it."
                    },
                rows =
                    MODEL_CATALOG.map { m ->
                        {
                            ModelRow(
                                model = m,
                                isInstalled = m.archive in installed,
                                selected = m.archive == modelName,
                                state = progress[m.archive],
                                anyBusy = busy,
                                onUse = {
                                    modelName = m.archive
                                    LocalEngine.reloadAsync(context)
                                },
                                onDownload = { confirmDownload = m },
                                onDelete = { confirmDelete = m },
                            )
                        }
                    },
            )
            settingsGroup(
                title = null,
                key = "fallback-switch",
                rows =
                    listOf(
                        {
                            SwitchRow(
                                "Use the cloud if the model isn't ready",
                                "Off: nothing is sent if the on-device model is missing. " +
                                    "On: audio goes to your cloud provider instead, and Verbatide tells you when that happens.",
                                icon = AppIcons.Cloud,
                                checked = cloudFallback,
                            ) { cloudFallback = it }
                        },
                    ),
            )
        }
        // Multilingual Whisper on the phone reads the language too; Parakeet
        // and the English-only models detect or ignore it.
        val localWhisper = useLocal && modelName.contains("whisper") && !modelName.contains(".en")
        if (!useLocal || cloudFallback || localWhisper) {
            settingsGroup(
                title = "Language",
                key = "language",
                rows =
                    listOf(
                        {
                            SettingsRow(
                                "Spoken language",
                                SettingsLogic.languageLabel(language).let {
                                    val scope =
                                        when {
                                            localWhisper -> "Used by Whisper on this phone and by cloud providers."
                                            else -> "Applies to cloud transcription."
                                        }
                                    if (language == "auto") {
                                        "Auto-detect. Some providers translate non-English speech, so pick yours to be safe. $scope"
                                    } else {
                                        "$it. $scope"
                                    }
                                },
                                icon = AppIcons.Language,
                                showChevron = true,
                            ) { languageDialog = true }
                        },
                    ),
            )
            providerSettings(providers)
        }
    }
}

/** True when the active network charges by the byte. Cheap and non-blocking. */
private fun isActiveNetworkMetered(context: Context): Boolean =
    try {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered == true
    } catch (_: Exception) {
        false
    }

@Composable
private fun ModelRow(
    model: Model,
    isInstalled: Boolean,
    selected: Boolean,
    state: ModelProgress?,
    anyBusy: Boolean,
    onUse: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val working = state is ModelProgress.Downloading || state == ModelProgress.Extracting
    val status =
        when {
            state is ModelProgress.Downloading -> "Downloading ${(state.fraction * 100).toInt()}%"
            state == ModelProgress.Extracting -> "Extracting…"
            state is ModelProgress.Failed -> "Error: ${state.message}"
            isInstalled && selected -> "Installed, in use"
            isInstalled -> "Installed"
            else -> "Not downloaded"
        }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                RadioRow(
                    title = model.name,
                    subtitle = "${model.quality} · ${model.sizeMb} MB · $status",
                    selected = selected && isInstalled,
                    enabled = !working && (isInstalled || !anyBusy),
                    onSelect = { if (isInstalled) onUse() else onDownload() },
                )
            }
            when {
                working -> Unit
                state is ModelProgress.Failed ->
                    TextButton(onClick = onDownload, enabled = !anyBusy) { Text("Retry") }
                !isInstalled ->
                    IconButton(onClick = onDownload, enabled = !anyBusy) {
                        Icon(AppIcons.Download, contentDescription = "Download ${model.name}")
                    }
                !selected ->
                    IconButton(onClick = onDelete) {
                        Icon(AppIcons.Delete, contentDescription = "Delete ${model.name}")
                    }
            }
        }
        when (state) {
            is ModelProgress.Downloading ->
                LinearProgressIndicator(
                    progress = { state.fraction },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .semantics { contentDescription = "Downloading ${model.name}, ${(state.fraction * 100).toInt()} percent" },
                )
            ModelProgress.Extracting ->
                LinearProgressIndicator(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .semantics { contentDescription = "Extracting ${model.name}" },
                )
            else -> Unit
        }
    }
}

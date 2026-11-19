package com.julianrottenberg.verbatide.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.LocalEngine
import com.julianrottenberg.verbatide.MODEL_CATALOG
import com.julianrottenberg.verbatide.Model
import com.julianrottenberg.verbatide.ModelDownloader
import com.julianrottenberg.verbatide.ProviderConfig.Purpose
import com.julianrottenberg.verbatide.R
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CUSTOM_LANGUAGE = "custom"

@Composable
fun TranscriptionScreen(
    nav: AppNav,
    downloadOnOpen: String? = null,
    vm: TranscriptionViewModel = viewModel(),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val onMessage: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    LaunchedEffect(vm) { vm.messages.collect { onMessage(it) } }

    var useLocal by rememberBooleanPref(AppPrefs.KEY_USE_LOCAL, true)
    var modelName by rememberStringPref(AppPrefs.KEY_MODEL_NAME, "")
    var cloudFallback by rememberBooleanPref(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, false)
    var language by rememberStringPref(AppPrefs.KEY_STT_LANGUAGE, "auto")

    val installed by vm.installed.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val busy = progress.values.any { it !is ModelProgress.Failed }

    var confirmDownload by remember { mutableStateOf<Model?>(null) }
    // Opened from Home's "Download …" step: offer that model once (the same
    // confirmation, with the metered-network warning), never again on rotation.
    var offeredOnOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(downloadOnOpen) {
        if (offeredOnOpen || downloadOnOpen == null) return@LaunchedEffect
        val m = MODEL_CATALOG.firstOrNull { it.archive == downloadOnOpen } ?: return@LaunchedEffect
        offeredOnOpen = true
        // Read the disk, not the list: the list may not have loaded yet.
        val onDisk = withContext(Dispatchers.IO) { ModelDownloader.isInstalled(context, m) }
        if (!onDisk && vm.progress.value[m.archive] == null) confirmDownload = m
    }
    var confirmDelete by remember { mutableStateOf<Model?>(null) }
    var languageDialog by remember { mutableStateOf(false) }
    var customLanguageDialog by remember { mutableStateOf(false) }

    val providers = rememberProviderSettingsState(Purpose.STT, onMessage)
    ProviderSettingsDialogs(providers)

    // A download runs in a foreground service with a progress notification.
    // On Android 13+ that notification needs permission; it is asked for once,
    // when the first download starts, and the download runs either way.
    val notificationPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = AppPrefs.of(context)
        if (prefs.getBoolean(AppPrefs.KEY_ASKED_NOTIFICATIONS, false)) return
        prefs.edit().putBoolean(AppPrefs.KEY_ASKED_NOTIFICATIONS, true).apply()
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    confirmDownload?.let { m ->
        val metered = remember(m) { isActiveNetworkMetered(context) }
        ConfirmDialog(
            title = stringResource(R.string.transcription_download_title, m.name),
            text =
                if (metered) {
                    stringResource(R.string.transcription_download_metered, m.sizeMb)
                } else {
                    stringResource(R.string.transcription_download_wifi, m.sizeMb)
                },
            confirmLabel = stringResource(R.string.transcription_download),
            destructive = false,
            icon = AppIcons.Download,
            onConfirm = {
                vm.download(m)
                askForNotificationsOnce()
            },
            onDismiss = { confirmDownload = null },
        )
    }
    confirmDelete?.let { m ->
        ConfirmDialog(
            title = stringResource(R.string.transcription_delete_model_title, m.name),
            text = stringResource(R.string.transcription_delete_model_body, m.sizeMb),
            confirmLabel = stringResource(R.string.transcription_delete_model),
            destructive = true,
            onConfirm = { vm.delete(m) },
            onDismiss = { confirmDelete = null },
        )
    }
    if (languageDialog) {
        val knownCodes = SettingsLogic.languages.map { it.code }
        val options = SettingsLogic.languages.map { it.code } + CUSTOM_LANGUAGE
        ChoiceDialog(
            title = resources.getString(R.string.transcription_language_title),
            options = options,
            selected = if (language in knownCodes) language else CUSTOM_LANGUAGE,
            label = { c ->
                if (c == CUSTOM_LANGUAGE) resources.getString(R.string.transcription_other_language) else resources.getString(SettingsLogic.languageLabelRes(c), c)
            },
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
        val invalidCode = stringResource(R.string.transcription_language_invalid)
        TextFieldDialog(
            title = stringResource(R.string.transcription_other_language_title),
            initial = if (language == "auto") "" else language,
            label = stringResource(R.string.transcription_language_code),
            placeholder = stringResource(R.string.transcription_language_placeholder),
            validate = { if (SettingsLogic.normalizeLanguageCode(it) == null) invalidCode else null },
            onSave = { raw ->
                SettingsLogic.normalizeLanguageCode(raw)?.let {
                    language = it
                    if (useLocal) LocalEngine.reloadAsync(context)
                }
            },
            onDismiss = { customLanguageDialog = false },
        )
    }

    ScreenScaffold(title = stringResource(R.string.transcription_title), onBack = nav::back, snackbarHostState = snackbar) {
        settingsGroup(
            title = resources.getString(R.string.transcription_engine_title),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        RadioRow(
                            stringResource(R.string.transcription_on_phone),
                            stringResource(R.string.transcription_on_phone_body),
                            selected = useLocal,
                        ) { useLocal = true }
                    },
                    {
                        RadioRow(
                            stringResource(R.string.transcription_cloud),
                            stringResource(R.string.transcription_cloud_body),
                            selected = !useLocal,
                        ) { useLocal = false }
                    },
                ),
        )

        if (useLocal) {
            settingsGroup(
                title = resources.getString(R.string.transcription_models_title),
                key = "models",
                footer =
                    if (installed.isEmpty()) {
                        resources.getString(R.string.transcription_no_model)
                    } else {
                        resources.getString(R.string.transcription_tap_model)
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
                                onCancel = { vm.cancel(m) },
                            )
                        }
                    },
            )
            settingsGroup(
                title = null,
                key = "fallback-switch",
                rows =
                    listOf<@Composable () -> Unit>(
                        {
                            SwitchRow(
                                stringResource(R.string.transcription_fallback_title),
                                stringResource(R.string.transcription_fallback_body),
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
                title = resources.getString(R.string.transcription_language_title),
                key = "language",
                rows =
                    listOf<@Composable () -> Unit>(
                        {
                            SettingsRow(
                                stringResource(R.string.transcription_spoken_language),
                                languageSummary(language, localWhisper),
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

/** The "Spoken language" subtitle: the chosen language plus what it affects. */
@Composable
private fun languageSummary(
    code: String,
    localWhisper: Boolean,
): String {
    val scope =
        if (localWhisper) {
            stringResource(R.string.transcription_language_scope_whisper)
        } else {
            stringResource(R.string.transcription_language_scope_cloud)
        }
    return if (code == "auto") {
        stringResource(R.string.transcription_language_auto, scope)
    } else {
        stringResource(R.string.transcription_language_named, stringResource(SettingsLogic.languageLabelRes(code), code), scope)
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
    onCancel: () -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val working = state is ModelProgress.Downloading || state == ModelProgress.Extracting
    val status =
        when {
            state is ModelProgress.Downloading -> stringResource(R.string.transcription_status_downloading, (state.fraction * 100).toInt())
            state == ModelProgress.Extracting -> stringResource(R.string.transcription_status_extracting)
            state is ModelProgress.Failed -> stringResource(R.string.transcription_status_error, state.message)
            isInstalled && selected -> stringResource(R.string.transcription_status_in_use)
            isInstalled -> stringResource(R.string.transcription_status_installed)
            else -> stringResource(R.string.transcription_status_not_downloaded)
        }
    Column {
        if (!isInstalled && state == null) {
            // Not on the phone yet: one tap target that says what it does,
            // instead of an empty radio next to a separate download icon.
            SettingsRow(
                title = model.name,
                subtitle = stringResource(R.string.transcription_model_subtitle_download, modelQuality(model), model.sizeMb),
                icon = AppIcons.Download,
                enabled = !anyBusy,
                onClick = onDownload,
            )
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                RadioRow(
                    title = model.name,
                    subtitle = stringResource(R.string.transcription_model_subtitle, modelQuality(model), model.sizeMb, status),
                    selected = selected && isInstalled,
                    enabled = !working && (isInstalled || !anyBusy),
                    onSelect = { if (isInstalled) onUse() else onDownload() },
                )
            }
            when {
                state is ModelProgress.Downloading ->
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.semantics { contentDescription = resources.getString(R.string.transcription_cancel_download_cd, model.name) },
                    ) { Text(stringResource(R.string.transcription_cancel_download)) }
                working -> Unit
                state is ModelProgress.Failed ->
                    TextButton(onClick = onDownload, enabled = !anyBusy) { Text(stringResource(R.string.transcription_retry)) }
                !selected ->
                    IconButton(onClick = onDelete) {
                        Icon(AppIcons.Delete, contentDescription = stringResource(R.string.transcription_delete_cd, model.name))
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
                            .semantics {
                                contentDescription =
                                    resources.getString(
                                        R.string.transcription_downloading_cd,
                                        model.name,
                                        (state.fraction * 100).toInt(),
                                    )
                            },
                )
            ModelProgress.Extracting ->
                LinearProgressIndicator(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .semantics { contentDescription = resources.getString(R.string.transcription_extracting_cd, model.name) },
                )
            else -> Unit
        }
    }
}

/** The catalog's description of [model] in the UI language. */
@Composable
private fun modelQuality(model: Model): String =
    when (model.archive) {
        "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8" -> stringResource(R.string.model_quality_parakeet_small)
        "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8" -> stringResource(R.string.model_quality_parakeet_v3)
        "sherpa-onnx-whisper-base" -> stringResource(R.string.model_quality_whisper)
        "sherpa-onnx-whisper-base.en" -> stringResource(R.string.model_quality_whisper_en)
        "sherpa-onnx-moonshine-tiny-en-int8" -> stringResource(R.string.model_quality_moonshine)
        else -> model.quality
    }

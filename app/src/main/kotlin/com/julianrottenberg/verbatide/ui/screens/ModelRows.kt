package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.Model
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.components.MetaChip
import com.julianrottenberg.verbatide.ui.components.rowLineHeight

/**
 * One on-device model: its name, then what to know about it as small chips
 * (size, languages, speed), then its state. Chips wrap as a group, so a long
 * label moves to the next line whole instead of breaking a sentence apart.
 */
@Composable
internal fun ModelRow(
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
    val resources = LocalResources.current
    val working = state is ModelProgress.Downloading || state == ModelProgress.Extracting
    val onPhone = isInstalled || state != null
    val enabled = if (onPhone) !working && (isInstalled || !anyBusy) else !anyBusy
    val inUse = isInstalled && selected
    Column {
        Row(Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                        .then(
                            if (onPhone) {
                                Modifier.selectable(
                                    selected = inUse,
                                    enabled = enabled,
                                    role = Role.RadioButton,
                                    onClick = { if (isInstalled) onUse() else onDownload() },
                                )
                            } else {
                                Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onDownload)
                            },
                        ).padding(start = 16.dp, end = if (onPhone && !working && !inUse) 0.dp else 16.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                // The icon sits on the title's line, however tall the row grows.
                Box(Modifier.width(40.dp).height(rowLineHeight()), contentAlignment = Alignment.CenterStart) {
                    if (onPhone) {
                        RadioButton(selected = inUse, onClick = null, enabled = enabled)
                    } else {
                        val tint = MaterialTheme.colorScheme.onSurfaceVariant
                        Icon(AppIcons.Download, contentDescription = null, tint = if (enabled) tint else tint.copy(alpha = 0.38f))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        model.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.38f) },
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetaChip(stringResource(R.string.model_size_chip, model.sizeMb))
                        modelFacts(model).forEach { MetaChip(it) }
                        if (isInstalled) {
                            MetaChip(
                                stringResource(if (inUse) R.string.transcription_status_in_use else R.string.transcription_status_installed),
                                icon = AppIcons.Check,
                                container = if (inUse) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                content = if (inUse) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    when (state) {
                        is ModelProgress.Downloading -> {
                            Text(
                                stringResource(R.string.transcription_status_downloading, (state.fraction * 100).toInt()),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            LinearProgressIndicator(
                                progress = { state.fraction },
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .semantics {
                                            contentDescription =
                                                resources.getString(R.string.transcription_downloading_cd, model.name, (state.fraction * 100).toInt())
                                        },
                            )
                        }
                        ModelProgress.Extracting -> {
                            Text(
                                stringResource(R.string.transcription_status_extracting),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            LinearProgressIndicator(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .semantics { contentDescription = resources.getString(R.string.transcription_extracting_cd, model.name) },
                            )
                        }
                        is ModelProgress.Failed ->
                            Text(
                                stringResource(R.string.transcription_status_error, state.message),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        null -> Unit
                    }
                }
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
                isInstalled && !selected ->
                    IconButton(onClick = onDelete) {
                        Icon(AppIcons.Delete, contentDescription = stringResource(R.string.transcription_delete_cd, model.name))
                    }
            }
        }
    }
}

/** The catalog's description of [model] in the UI language: languages first, then how it behaves. */
@Composable
internal fun modelFacts(model: Model): List<String> =
    when (model.archive) {
        "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8" ->
            listOf(stringResource(R.string.model_lang_en), stringResource(R.string.model_trait_fast))
        "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8" ->
            listOf(
                stringResource(R.string.model_lang_eu),
                stringResource(R.string.model_trait_accurate),
                stringResource(R.string.model_trait_recent_phone),
            )
        "sherpa-onnx-whisper-base" -> listOf(stringResource(R.string.model_lang_multi), stringResource(R.string.model_trait_slow))
        "sherpa-onnx-whisper-base.en" -> listOf(stringResource(R.string.model_lang_en), stringResource(R.string.model_trait_slow))
        "sherpa-onnx-moonshine-tiny-en-int8" -> listOf(stringResource(R.string.model_lang_en), stringResource(R.string.model_trait_fastest))
        else -> listOf(model.quality)
    }

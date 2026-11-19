package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.components.StatusPill
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HistoryRow(
    entry: HistoryEntry,
    onClick: () -> Unit,
) {
    val time = remember(entry.ts) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.ts)) }
    val resources = LocalResources.current
    val providerModel = listOf(providerLabel(resources, entry.provider), entry.model).filter { it.isNotBlank() }.joinToString(" · ")
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(time, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (providerModel.isNotBlank() || entry.cleanupChanged() || entry.recording.isNotBlank()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (providerModel.isNotBlank()) {
                        StatusPill(
                            text = providerModel,
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            content = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    if (entry.cleanupChanged()) {
                        StatusPill(
                            text = stringResource(R.string.history_badge_cleaned),
                            container = VerbatideThemeExt.colors.successContainer,
                            content = VerbatideThemeExt.colors.onSuccessContainer,
                            icon = AppIcons.AutoFixHigh,
                        )
                    }
                    if (entry.recording.isNotBlank()) {
                        StatusPill(
                            text = stringResource(R.string.history_badge_audio),
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer,
                            icon = AppIcons.PlayArrow,
                        )
                    }
                }
            }
            if (entry.failure.isNotBlank()) {
                Text(
                    text = stringResource(R.string.history_issue, failureText(entry.failure)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun HistoryEntry.cleanupChanged(): Boolean = cleaned && rawText.isNotBlank() && rawText != text

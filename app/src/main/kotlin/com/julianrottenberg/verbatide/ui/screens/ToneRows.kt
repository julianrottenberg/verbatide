package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.AppToneMapping
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.Tone
import com.julianrottenberg.verbatide.ui.AppIcons

@Composable
internal fun ToneRow(
    tone: Tone,
    assigned: List<AppToneMapping>,
    apps: List<LauncherApp>,
    onClick: () -> Unit,
) {
    val resources = LocalResources.current
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(tone.displayLabel(resources), style = MaterialTheme.typography.titleMedium)
            Text(tone.displayDescription(resources), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (assigned.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    assigned.take(5).forEach { mapping ->
                        AppIcon(
                            app = apps.firstOrNull { it.packageName == mapping.packageName },
                            size = 28.dp,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    if (assigned.size > 5) {
                        Text("+${assigned.size - 5}", style = MaterialTheme.typography.labelLarge)
                    }
                }
                Text(
                    pluralStringResource(R.plurals.tones_assigned_count, assigned.size, assigned.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    stringResource(R.string.tones_no_apps_assigned),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun AssignedAppRow(
    mapping: AppToneMapping,
    app: LauncherApp?,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(app = app)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(mapping.appLabel, style = MaterialTheme.typography.bodyLarge)
                Text(mapping.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove, enabled = enabled) {
                Icon(AppIcons.Close, contentDescription = stringResource(R.string.tones_remove_cd, mapping.appLabel))
            }
        }
    }
}

@Composable
internal fun AppPickerRow(
    app: LauncherApp,
    selected: Boolean,
    currentTone: String?,
    onToggle: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
                .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected, onCheckedChange = null)
        Spacer(Modifier.width(4.dp))
        AppIcon(app = app)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge)
            if (currentTone != null) {
                Text(
                    stringResource(R.string.tones_current, currentTone),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AppIcon(
    app: LauncherApp?,
    size: Dp = 40.dp,
) {
    val icon = app?.icon
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = Modifier.size(size),
            contentScale = ContentScale.Fit,
        )
    } else {
        Icon(
            AppIcons.PhoneAndroid,
            contentDescription = null,
            modifier = Modifier.size(size),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

package com.julianrottenberg.verbatide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.theme.SectionLabelStyle
import kotlin.math.roundToInt

/** Uppercase-ish label that starts a group; announced as a heading by TalkBack. */
@Composable
fun SectionHeader(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = SectionLabelStyle,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            modifier
                .padding(start = 8.dp, end = 8.dp, top = 24.dp, bottom = 8.dp)
                .semantics { heading() },
    )
}

/**
 * A titled panel of related rows. Rows inside are separated by inset dividers;
 * the panel itself is a quiet rounded surface, not a card per row.
 */
fun LazyListScope.settingsGroup(
    title: String?,
    key: String? = title,
    footer: String? = null,
    rows: List<@Composable () -> Unit>,
) {
    if (rows.isEmpty()) return
    item(key = key?.let { "group-$it" }) {
        Column {
            if (title != null) SectionHeader(title)
            SettingsPanel {
                rows.forEachIndexed { i, row ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    row()
                }
            }
            if (footer != null) {
                Text(
                    footer,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
        }
    }
}

@Composable
fun SettingsPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
}

/**
 * Height of one title line at the current font scale. Icons and switches sit
 * in a box this tall at the top of the row, so on a row whose text wraps they
 * stay beside the title instead of drifting to the middle of the whole row.
 */
@Composable
fun rowLineHeight(): Dp = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }

@Composable
private fun RowIcon(
    icon: ImageVector?,
    enabled: Boolean = true,
) {
    Box(Modifier.width(40.dp).height(rowLineHeight()), contentAlignment = Alignment.CenterStart) {
        if (icon != null) {
            val tint = MaterialTheme.colorScheme.onSurfaceVariant
            Icon(icon, contentDescription = null, tint = if (enabled) tint else tint.copy(alpha = 0.38f), modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
private fun RowTexts(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) titleColor else titleColor.copy(alpha = 0.38f))
        if (!subtitle.isNullOrBlank()) {
            val sub = MaterialTheme.colorScheme.onSurfaceVariant
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) sub else sub.copy(alpha = 0.6f),
            )
        }
    }
}

/** Navigational or action row. A chevron is shown when it opens another screen. */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    showChevron: Boolean = false,
    onLongClickLabel: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** The section shown beside the list in the two-pane Settings layout. */
    selected: Boolean = false,
    onClick: (() -> Unit)?,
) {
    val color =
        when {
            // A disabled destructive row is grey like any disabled row: a
            // faded red reads as pale pink and fails contrast for no benefit.
            destructive && enabled -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
                .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
                .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = if (subtitle.isNullOrBlank()) Alignment.CenterVertically else Alignment.Top,
    ) {
        RowIcon(icon, enabled)
        RowTexts(
            title,
            subtitle,
            titleColor = color,
            modifier = Modifier.weight(1f),
            enabled = enabled,
        )
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
        if (showChevron) {
            Icon(
                AppIcons.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp).align(Alignment.CenterVertically),
            )
        }
    }
}

/**
 * Whole row toggles; the Switch is visual only (onCheckedChange = null), so
 * TalkBack announces one "switch, on/off" control instead of two.
 *
 * [detail] is longer explanatory text. It runs under the title and the switch
 * at the full row width, so a long sentence does not squeeze into the narrow
 * column between the icon and the switch.
 */
@Composable
fun SwitchRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    checked: Boolean,
    enabled: Boolean = true,
    detail: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    val lineHeight = rowLineHeight()
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = if (subtitle.isNullOrBlank()) Alignment.CenterVertically else Alignment.Top) {
            RowIcon(icon, enabled)
            RowTexts(title, subtitle, modifier = Modifier.weight(1f), enabled = enabled)
            Spacer(Modifier.width(12.dp))
            // Centred on the first line, whatever the font scale.
            Box(Modifier.height(lineHeight), contentAlignment = Alignment.Center) {
                Switch(checked = checked, onCheckedChange = null, enabled = enabled)
            }
        }
        if (!detail.isNullOrBlank()) {
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.6f),
                modifier = Modifier.padding(start = 40.dp, top = 8.dp),
            )
        }
    }
}

/**
 * A whole-number setting picked from [range] in steps of [step]. [valueText]
 * is shown beside the title and is what TalkBack reads for the slider, rather
 * than a percentage of the range.
 */
@Composable
fun SliderRow(
    title: String,
    valueText: String,
    value: Int,
    range: IntRange,
    step: Int,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onValueChange: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            RowIcon(icon)
            RowTexts(title, subtitle, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Text(valueText, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { v -> v.roundToInt().let { if (it != value) onValueChange(it) } },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            // Positions between the two ends.
            steps = ((range.last - range.first) / step - 1).coerceAtLeast(0),
            modifier =
                Modifier.padding(start = 40.dp).semantics {
                    contentDescription = title
                    stateDescription = valueText
                },
        )
    }
}

/** One option of a single-choice list; the row is the radio button. */
@Composable
fun RadioRow(
    title: String,
    subtitle: String? = null,
    selected: Boolean,
    enabled: Boolean = true,
    onSelect: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        // With a subtitle (which wraps at large text sizes) the radio stays
        // beside the title it belongs to instead of drifting to the middle.
        verticalAlignment = if (subtitle == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        Box(Modifier.width(40.dp).height(rowLineHeight()), contentAlignment = Alignment.CenterStart) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
        }
        RowTexts(title, subtitle, modifier = Modifier.weight(1f), enabled = enabled)
    }
}

/** Small status dot + label used in summaries. Never color alone: the label says it. */
@Composable
fun StatusPill(
    text: String,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Surface(color = container, contentColor = content, shape = CircleShape, modifier = modifier) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Empty list placeholder: names what will appear and offers the next step. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(32.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}

package com.julianrottenberg.verbatide.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt

/**
 * A small label for one fact about an item (a model's size, its languages).
 * Static text, never a control: tapping the row it sits in is what acts.
 */
@Composable
fun MetaChip(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.extraSmall, modifier = modifier) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** What one chip of an [activeNow] header says. [warning] turns it amber: something needs attention. */
@Immutable
data class SummaryChip(
    val text: String,
    val icon: ImageVector? = null,
    val warning: Boolean = false,
)

/**
 * A quiet "what is active right now" line at the top of a settings screen:
 * a label and a few neutral chips, in the spirit of Home's "Your setup". No
 * fill of its own, so the screen keeps a single saturated element.
 */
fun LazyListScope.activeNow(chips: List<SummaryChip>) {
    if (chips.isEmpty()) return
    item(key = "active-now") {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.summary_active_now),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
            val ext = VerbatideThemeExt.colors
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                chips.forEach { chip ->
                    StatusPill(
                        chip.text,
                        if (chip.warning) ext.warningContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        if (chip.warning) ext.onWarningContainer else MaterialTheme.colorScheme.onSurface,
                        icon = chip.icon,
                    )
                }
            }
        }
    }
}

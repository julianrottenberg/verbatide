package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SensitiveClip
import com.julianrottenberg.verbatide.SetupStatus
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.SettingsPanel

/**
 * The last step of setup and the first real use of the app. When setup has
 * just been finished here, the field takes focus, which brings up the
 * keyboard and, with the service on, the round dictation button.
 */
@Composable
internal fun TryItCard(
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
internal fun LastDictationCard(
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
internal fun TipsCard(s: SetupStatus) {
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

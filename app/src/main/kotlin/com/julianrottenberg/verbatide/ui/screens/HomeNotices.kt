package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt

/**
 * Once, when the key that protects stored history is gone (a reset keystore, app
 * data restored onto another phone): the old file is set aside unread, so say
 * so instead of letting History look empty without a reason.
 */
@Composable
internal fun HistoryLockedCard(onDismiss: () -> Unit) {
    val ext = VerbatideThemeExt.colors
    Surface(
        color = ext.warningContainer,
        contentColor = ext.onWarningContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_history_locked_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_history_locked_body), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_history_locked_dismiss)) }
            }
        }
    }
}

/**
 * Shown while this phone can keep History only unencrypted (its Keystore does
 * not work) and the user has not chosen: until then nothing new is saved to
 * History. "Save unencrypted" records the yes ([LocalData.allowPlain]); "Turn
 * History off" answers it the other way.
 */
@Composable
internal fun HistoryPlainCard(
    onAllow: () -> Unit,
    onTurnOff: () -> Unit,
) {
    val ext = VerbatideThemeExt.colors
    Surface(
        color = ext.warningContainer,
        contentColor = ext.onWarningContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_history_plain_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_history_plain_body), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onAllow) { Text(stringResource(R.string.home_history_plain_allow)) }
                TextButton(onClick = onTurnOff) { Text(stringResource(R.string.home_history_plain_off)) }
            }
        }
    }
}

/**
 * Shown while [SecurePrefs.KEY_KEYS_NEED_REENTRY] is set: keys saved by a
 * version before 0.12 were in the deprecated key store and could not be carried
 * over, so the next cloud dictation would fail without a reason. Dismissing
 * clears the flag; "Add keys" opens Settings › Transcription.
 */
@Composable
internal fun KeysReentryCard(
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = VerbatideThemeExt.colors
    Surface(
        color = ext.warningContainer,
        contentColor = ext.onWarningContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_keys_reentry_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_keys_reentry_body), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpen) { Text(stringResource(R.string.home_keys_reentry_open)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_keys_reentry_dismiss)) }
            }
        }
    }
}

/**
 * Once after an update from before 0.13 (see [com.julianrottenberg.verbatide.ShortcutNotice]):
 * an accessibility button still assigned to Verbatide now switches the
 * service off. "Open accessibility settings" goes to Verbatide's own page,
 * where the shortcut can be turned off.
 */
@Composable
internal fun ShortcutChangedCard(
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = VerbatideThemeExt.colors
    Surface(
        color = ext.warningContainer,
        contentColor = ext.onWarningContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_shortcut_changed_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_shortcut_changed_body), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpen) { Text(stringResource(R.string.home_shortcut_changed_open)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_shortcut_changed_dismiss)) }
            }
        }
    }
}

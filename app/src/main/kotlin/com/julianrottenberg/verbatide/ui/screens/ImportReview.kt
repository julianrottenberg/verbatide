package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/** Shows what a backup would change and applies it only after confirmation. */
@Composable
fun ImportReviewDialog(
    json: String,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // Wired to SettingsBackup.plan/apply once that API lands.
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import settings") },
        text = { Text("Import review is being rebuilt. Nothing was changed.") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

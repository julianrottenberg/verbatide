package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.CleanupGuard
import com.julianrottenberg.verbatide.CleanupLevel
import com.julianrottenberg.verbatide.PostProcessor
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.RedoCleanup
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ChoiceDialog
import com.julianrottenberg.verbatide.ui.components.RadioRow
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsPanel
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.TextFieldDialog
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import com.julianrottenberg.verbatide.ui.rememberBooleanPref
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick
import com.julianrottenberg.verbatide.ui.rememberStringPref
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

@Composable
fun CleanupScreen(nav: AppNav) {
    val context = LocalContext.current
    val prefs = rememberMainPrefs()
    val tick by rememberPrefsTick(prefs)
    var enabled by rememberBooleanPref("use_post_processing", false)
    var levelKey by rememberStringPref(CleanupLevel.KEY, CleanupLevel.DEFAULT.key)
    var guard by rememberBooleanPref(CleanupLevel.KEY_GUARD, CleanupLevel.DEF_GUARD)
    var reasoningKey by rememberStringPref("reasoning_effort", "off")
    val level = CleanupLevel.fromKey(levelKey)
    var editingPrompt by remember { mutableStateOf(false) }
    var choosingReasoning by remember { mutableStateOf(false) }
    val providerSummary = remember(tick) { ProviderConfig.chatSummary(prefs) }

    ScreenScaffold(title = "Cleanup", onBack = nav::back) {
        settingsGroup(
            title = null,
            key = "switch",
            footer =
                "After transcription, a chat model can tidy the text. It runs on the cleanup provider " +
                    "below and needs its API key. Off: you get the transcript exactly as recognized.",
            rows =
                listOf(
                    {
                        SwitchRow(
                            "Clean up transcripts",
                            if (enabled) "On · ${level.title}" else "Off",
                            AppIcons.AutoFixHigh,
                            checked = enabled,
                        ) { enabled = it }
                    },
                ),
        )
        if (enabled) {
            settingsGroup(
                title = "How much to change",
                key = "levels",
                rows =
                    CleanupLevel.entries.map<CleanupLevel, @Composable () -> Unit> { l ->
                        {
                            RadioRow(
                                title = if (l == CleanupLevel.DEFAULT) "${l.title} (recommended)" else l.title,
                                subtitle = l.summary,
                                selected = level == l,
                            ) { levelKey = l.key }
                        }
                    } +
                        if (level == CleanupLevel.CUSTOM) {
                            listOf<@Composable () -> Unit>(
                                {
                                    SettingsRow(
                                        "Edit custom prompt",
                                        remember(tick) { CleanupLevel.promptFor(prefs).lineSequence().firstOrNull()?.take(80) },
                                        AppIcons.Edit,
                                    ) { editingPrompt = true }
                                },
                            )
                        } else {
                            emptyList()
                        },
            )
            settingsGroup(
                title = "Safety",
                key = "guard",
                rows =
                    listOf(
                        {
                            SwitchRow(
                                "Protect my wording",
                                if (guard) {
                                    "If cleanup changes more of your words than \"${level.title}\" allows, your words are inserted instead"
                                } else {
                                    "Off: whatever the model returns is inserted"
                                },
                                AppIcons.Shield,
                                checked = guard,
                            ) { guard = it }
                        },
                    ),
            )
            settingsGroup(
                title = "Provider",
                key = "provider",
                footer = "Choose the cleanup provider, its key and fallbacks in the provider settings.",
                rows =
                    listOf(
                        {
                            CleanupProviderRows(nav, providerSummary)
                        },
                        {
                            SettingsRow(
                                "Reasoning effort",
                                PostProcessor.Reasoning.fromKey(reasoningKey).let { "${it.label}: ${it.subtitle}" },
                                AppIcons.Speed,
                            ) { choosingReasoning = true }
                        },
                    ),
            )
            item(key = "try") { TryCleanupCard(level) }
        }
    }

    if (editingPrompt) {
        TextFieldDialog(
            title = "Custom prompt",
            initial = remember { CleanupLevel.promptFor(prefs) },
            singleLine = false,
            supportingText = "Sent as the system message. The transcript arrives inside <transcript> tags.",
            onSave = { text ->
                prefs.edit().putString(CleanupLevel.KEY_CUSTOM_PROMPT, text.ifBlank { CleanupLevel.LIGHT_PROMPT }).apply()
            },
            onDismiss = { editingPrompt = false },
            validate = { if (it.length > PostProcessor.MAX_PROMPT_CHARS) "Too long (max ${PostProcessor.MAX_PROMPT_CHARS} characters)" else null },
        )
    }
    if (choosingReasoning) {
        ChoiceDialog(
            title = "Reasoning effort",
            options = PostProcessor.Reasoning.entries.toList(),
            selected = PostProcessor.Reasoning.fromKey(reasoningKey),
            label = { it.label },
            description = { it.subtitle },
            onSelect = { reasoningKey = it.key },
            onDismiss = { choosingReasoning = false },
        )
    }
}

/**
 * Provider rows for cleanup. The shared provider picker is reused here once it
 * exists; until then this links to it via the summary.
 */
@Composable
private fun CleanupProviderRows(
    nav: AppNav,
    summary: String,
) {
    // Temporary until the shared provider picker (ProviderSettings.kt) lands.
    val context = LocalContext.current
    SettingsRow("Cleanup provider", summary, AppIcons.Cloud, showChevron = true) {
        context.startActivity(android.content.Intent(context, com.julianrottenberg.verbatide.LegacySettingsActivity::class.java))
    }
}

/**
 * Lets the user try the current level on a sentence and see exactly what the
 * model changed and whether the wording guard would accept it.
 */
@Composable
private fun TryCleanupCard(level: CleanupLevel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var verdict by remember { mutableStateOf<String?>(null) }

    Column(Modifier.padding(top = 24.dp)) {
        SettingsPanel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Try it", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Type or paste a sentence the way a transcript would look, and see what \"${level.title}\" does to it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Transcript") },
                    placeholder = { Text("um so i think we should ship it on friday what do you think") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = input.isNotBlank() && !running,
                        onClick = {
                            running = true
                            result = null
                            verdict = null
                            val text = input.trim()
                            scope.launch {
                                val done = CompletableDeferred<RedoCleanup.Outcome>()
                                RedoCleanup.run(context.applicationContext, text) { done.complete(it) }
                                val outcome = done.await()
                                running = false
                                if (outcome.text != null) {
                                    result = outcome.text
                                    val v = CleanupGuard.check(text, outcome.text, CleanupGuard.allowedFor(level, hasTone = false))
                                    val pct = (v.changeRatio * 100).toInt()
                                    verdict =
                                        if (v is CleanupGuard.Verdict.Reject) {
                                            "$pct% of words changed. Protect my wording would keep your original."
                                        } else {
                                            "$pct% of words changed. Within what \"${level.title}\" allows."
                                        }
                                } else {
                                    verdict = "Cleanup failed: ${outcome.error ?: "unknown error"}"
                                }
                            }
                        },
                    ) {
                        Icon(AppIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Run cleanup")
                    }
                    if (running) {
                        Spacer(Modifier.width(16.dp))
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    }
                }
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    result?.let {
                        SelectionContainer { Text(it, style = MaterialTheme.typography.bodyLarge) }
                    }
                    verdict?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

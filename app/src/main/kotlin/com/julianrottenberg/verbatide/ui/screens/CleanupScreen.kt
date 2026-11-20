package com.julianrottenberg.verbatide.ui.screens

import com.julianrottenberg.verbatide.AppPrefs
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
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.CleanupGuard
import com.julianrottenberg.verbatide.CleanupLevel
import com.julianrottenberg.verbatide.PostProcessor
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.RedoCleanup
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ChoiceDialog
import com.julianrottenberg.verbatide.ui.components.RadioRow
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsPanel
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SummaryChip
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.TextFieldDialog
import com.julianrottenberg.verbatide.ui.components.activeNow
import com.julianrottenberg.verbatide.ui.components.advancedSwitch
import com.julianrottenberg.verbatide.ui.components.rememberShowAdvanced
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
    val resources = LocalResources.current
    val prefs = rememberMainPrefs()
    val tick by rememberPrefsTick(prefs)
    var advanced by rememberShowAdvanced()
    var enabled by rememberBooleanPref(AppPrefs.KEY_CLEANUP_ON, false)
    var levelKey by rememberStringPref(CleanupLevel.KEY, CleanupLevel.DEFAULT.key)
    var guard by rememberBooleanPref(CleanupLevel.KEY_GUARD, CleanupLevel.DEF_GUARD)
    var reasoningKey by rememberStringPref(AppPrefs.KEY_REASONING, "off")
    val level = CleanupLevel.fromKey(levelKey)
    var editingPrompt by remember { mutableStateOf(false) }
    var choosingReasoning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val providers =
        rememberProviderSettingsState(ProviderConfig.Purpose.CHAT) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    ProviderSettingsDialogs(providers)

    val summary = cleanupSummary(enabled, level, guard, providers)
    ScreenScaffold(
        title = stringResource(R.string.cleanup_title),
        onBack = nav::back,
        snackbarHostState = snackbar,
        // Wide windows: what to change on the left, who does it and the trial on the right.
        secondary = {
            if (enabled) {
                providerSettings(providers, advanced)
                item(key = "try") { TryCleanupCard(level) }
                advancedSwitch(advanced) { advanced = it }
            }
        },
    ) {
        activeNow(summary)
        settingsGroup(
            title = null,
            key = "switch",
            footer = resources.getString(R.string.cleanup_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            stringResource(R.string.cleanup_switch_title),
                            if (enabled) stringResource(R.string.cleanup_switch_on, stringResource(level.titleRes)) else stringResource(R.string.toggle_off),
                            AppIcons.AutoFixHigh,
                            checked = enabled,
                        ) { enabled = it }
                    },
                ),
        )
        if (enabled) {
            settingsGroup(
                title = resources.getString(R.string.cleanup_levels_title),
                key = "levels",
                rows =
                    CleanupLevel.entries.map<CleanupLevel, @Composable () -> Unit> { l ->
                        {
                            val title = stringResource(l.titleRes)
                            RadioRow(
                                title = if (l == CleanupLevel.DEFAULT) stringResource(R.string.cleanup_level_recommended, title) else title,
                                subtitle = stringResource(l.summaryRes),
                                selected = level == l,
                            ) { levelKey = l.key }
                        }
                    } +
                        if (level == CleanupLevel.CUSTOM) {
                            listOf<@Composable () -> Unit>(
                                {
                                    SettingsRow(
                                        stringResource(R.string.cleanup_edit_prompt),
                                        remember(tick) { CleanupLevel.promptFor(prefs).lineSequence().firstOrNull()?.take(80) },
                                        AppIcons.Edit,
                                    ) { editingPrompt = true }
                                },
                            )
                        } else {
                            emptyList()
                        },
            )
        }
        if (enabled && advanced) {
            settingsGroup(
                title = resources.getString(R.string.cleanup_safety_title),
                key = "guard",
                rows =
                    listOf<@Composable () -> Unit>(
                        {
                            SwitchRow(
                                stringResource(R.string.cleanup_guard_title),
                                if (guard) {
                                    stringResource(R.string.cleanup_guard_on, stringResource(level.titleRes))
                                } else {
                                    stringResource(R.string.cleanup_guard_off)
                                },
                                AppIcons.Shield,
                                checked = guard,
                            ) { guard = it }
                        },
                    ),
            )
            settingsGroup(
                title = resources.getString(R.string.cleanup_behaviour_title),
                key = "reasoning",
                rows =
                    listOf<@Composable () -> Unit>(
                        {
                            val reasoning = PostProcessor.Reasoning.fromKey(reasoningKey)
                            SettingsRow(
                                stringResource(R.string.cleanup_reasoning_title),
                                stringResource(
                                    R.string.cleanup_reasoning_summary,
                                    stringResource(reasoning.labelRes),
                                    stringResource(reasoning.subtitleRes),
                                ),
                                AppIcons.Speed,
                            ) { choosingReasoning = true }
                        },
                    ),
            )
        }
    }

    if (editingPrompt) {
        val tooLong = stringResource(R.string.cleanup_prompt_too_long, PostProcessor.MAX_PROMPT_CHARS)
        TextFieldDialog(
            title = stringResource(R.string.cleanup_custom_prompt_title),
            initial = remember { CleanupLevel.promptFor(prefs) },
            singleLine = false,
            supportingText = stringResource(R.string.cleanup_custom_prompt_support),
            onSave = { text ->
                prefs.edit().putString(CleanupLevel.KEY_CUSTOM_PROMPT, text.ifBlank { CleanupLevel.LIGHT_PROMPT }).apply()
            },
            onDismiss = { editingPrompt = false },
            validate = { if (it.length > PostProcessor.MAX_PROMPT_CHARS) tooLong else null },
        )
    }
    if (choosingReasoning) {
        val labels = PostProcessor.Reasoning.entries.associateWith { resources.getString(it.labelRes) }
        val descriptions = PostProcessor.Reasoning.entries.associateWith { resources.getString(it.subtitleRes) }
        ChoiceDialog(
            title = stringResource(R.string.cleanup_reasoning_title),
            options = PostProcessor.Reasoning.entries.toList(),
            selected = PostProcessor.Reasoning.fromKey(reasoningKey),
            label = { labels.getValue(it) },
            description = { descriptions.getValue(it) },
            onSelect = { reasoningKey = it.key },
            onDismiss = { choosingReasoning = false },
        )
    }
}

/** The "Active now" chips: whether cleanup runs, how much it may change, and what answers for it. */
@Composable
private fun cleanupSummary(
    enabled: Boolean,
    level: CleanupLevel,
    guard: Boolean,
    providers: ProviderSettingsState,
): List<SummaryChip> {
    if (!enabled) return listOf(SummaryChip(stringResource(R.string.home_cleanup_off), AppIcons.AutoFixHigh))
    val chips = ArrayList<SummaryChip>()
    chips += SummaryChip(stringResource(R.string.home_cleanup_level, stringResource(level.titleRes)), AppIcons.AutoFixHigh)
    if (guard) chips += SummaryChip(stringResource(R.string.summary_guard_on), AppIcons.Shield)
    val primary = ProviderConfig.primary(providers.prefs, ProviderConfig.Purpose.CHAT).also { providers.prefsTick.value }
    chips +=
        if (providers.keysLoaded && !providers.hasKey(primary)) {
            SummaryChip(stringResource(R.string.home_cleanup_no_key), AppIcons.Warning, warning = true)
        } else {
            SummaryChip(stringResource(R.string.summary_via, primary.displayName), AppIcons.Cloud)
        }
    return chips
}

/**
 * Lets the user try the current level on a sentence and see exactly what the
 * model changed and whether the wording guard would accept it.
 */
@Composable
private fun TryCleanupCard(level: CleanupLevel) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var verdict by remember { mutableStateOf<String?>(null) }

    Column(Modifier.padding(top = 24.dp)) {
        SettingsPanel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.cleanup_try_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.cleanup_try_body, resources.getString(level.titleRes)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text(stringResource(R.string.cleanup_try_label)) },
                    placeholder = { Text(stringResource(R.string.cleanup_try_placeholder)) },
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
                                    val v = CleanupGuard.check(text, outcome.text, level, hasTone = false)
                                    val pct = (v.changeRatio * 100).toInt()
                                    verdict =
                                        if (v is CleanupGuard.Verdict.Reject) {
                                            resources.getString(R.string.cleanup_verdict_reject, pct)
                                        } else {
                                            resources.getString(R.string.cleanup_verdict_ok, pct, resources.getString(level.titleRes))
                                        }
                                } else {
                                    verdict =
                                        resources.getString(
                                            R.string.cleanup_failed,
                                            outcome.error ?: resources.getString(R.string.cleanup_unknown_error),
                                        )
                                }
                            }
                        },
                    ) {
                        Icon(AppIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.cleanup_try_run))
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

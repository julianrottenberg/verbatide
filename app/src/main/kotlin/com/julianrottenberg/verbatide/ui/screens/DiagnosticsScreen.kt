package com.julianrottenberg.verbatide.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.LogStore
import com.julianrottenberg.verbatide.QuotaChecker
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.EmptyState
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SectionHeader
import com.julianrottenberg.verbatide.ui.components.SettingsPanel
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import com.julianrottenberg.verbatide.ui.rememberBooleanPref
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DiagnosticsScreen(
    nav: AppNav,
    vm: DiagnosticsViewModel = viewModel(),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val prefs = rememberMainPrefs()
    val tick by rememberPrefsTick(prefs)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(vm) { vm.messages.collect { msg -> scope.launch { snackbar.showSnackbar(msg) } } }

    val checking by vm.checking.collectAsStateWithLifecycle()
    val bench by vm.bench.collectAsStateWithLifecycle()
    val report by vm.report.collectAsStateWithLifecycle()
    var showLog by remember { mutableStateOf(false) }

    // The usage summary is stored in the same prefs file, so the tick keeps it current;
    // `checking` re-reads it once a manual check finishes.
    val usageSummary = remember(tick, checking) { QuotaChecker.describe(context, prefs) }
    val benchActive = bench is BenchmarkState.Preparing || bench is BenchmarkState.Installing || bench is BenchmarkState.Running

    BenchmarkDialogs(vm, bench)
    if (showLog) DiagnosticLogDialog(onClose = { showLog = false })

    var dailyCheck by rememberBooleanPref(QuotaChecker.KEY_DAILY_CHECK, QuotaChecker.DEF_DAILY_CHECK)

    ScreenScaffold(title = stringResource(R.string.diagnostics_title), onBack = nav::back, snackbarHostState = snackbar) {
        settingsGroup(
            title = resources.getString(R.string.diagnostics_providers_title),
            footer = resources.getString(R.string.diagnostics_providers_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            stringResource(R.string.diagnostics_daily_title),
                            if (dailyCheck) {
                                stringResource(R.string.diagnostics_daily_on)
                            } else {
                                stringResource(R.string.toggle_off)
                            },
                            AppIcons.Timer,
                            checked = dailyCheck,
                        ) { dailyCheck = it }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.diagnostics_check_now),
                            if (checking) stringResource(R.string.diagnostics_checking) else usageSummary,
                            icon = AppIcons.Refresh,
                            enabled = !checking,
                            trailing =
                                if (checking) {
                                    {
                                        CircularProgressIndicator(
                                            Modifier
                                                .padding(4.dp)
                                                .semantics { contentDescription = resources.getString(R.string.diagnostics_checking_cd) },
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                } else {
                                    null
                                },
                        ) { vm.checkUsageNow() }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.diagnostics_benchmark),
                            if (benchActive) {
                                stringResource(R.string.diagnostics_benchmark_running)
                            } else {
                                stringResource(R.string.diagnostics_benchmark_hint)
                            },
                            icon = AppIcons.Speed,
                            enabled = !benchActive,
                        ) { vm.startBenchmark() }
                    },
                ),
        )

        if (benchActive) {
            item(key = "bench-progress") { BenchmarkProgressCard(bench, vm::cancelBenchmark) }
        }
        report?.let { r ->
            item(key = "bench-report") { BenchmarkReport(r.asText(context), onClear = vm::clearReport) }
        }

        settingsGroup(
            title = resources.getString(R.string.diagnostics_logs_title),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SettingsRow(
                            stringResource(R.string.diagnostics_log_row),
                            stringResource(R.string.diagnostics_log_sub),
                            icon = AppIcons.BugReport,
                            showChevron = true,
                        ) { showLog = true }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.diagnostics_history_row),
                            stringResource(R.string.diagnostics_history_sub),
                            icon = AppIcons.History,
                            showChevron = true,
                        ) { nav.open(Routes.HISTORY) }
                    },
                ),
        )
    }
}

// ---------------------------------------------------------------------------
// Benchmark
// ---------------------------------------------------------------------------

/** Body of the "Run benchmark?" confirmation, composed from plurals in strings.xml. */
@Composable
private fun benchmarkConfirmText(plan: BenchmarkPlan): String {
    val seconds = SettingsLogic.secondsLabel(plan.seconds)
    val localNote =
        if (plan.localCount > 0) {
            " " + pluralStringResource(R.plurals.benchmark_confirm_local, plan.localCount, plan.localCount)
        } else {
            ""
        }
    val body =
        pluralStringResource(
            R.plurals.benchmark_confirm_body,
            plan.sttCount + plan.chatCount,
            plan.sttCount,
            plan.chatCount,
            localNote,
            seconds,
        )
    val missingNote =
        if (plan.missing.isNotEmpty()) {
            " " + pluralStringResource(R.plurals.benchmark_confirm_missing, plan.missing.size, plan.missing.size)
        } else {
            ""
        }
    return body + missingNote
}

@Composable
private fun BenchmarkDialogs(
    vm: DiagnosticsViewModel,
    state: BenchmarkState,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    when (state) {
        BenchmarkState.NoAudio ->
            AlertDialog(
                onDismissRequest = { vm.dismissPrompt(state) },
                title = { Text(stringResource(R.string.benchmark_no_audio_title)) },
                text = {
                    Text(stringResource(R.string.benchmark_no_audio_body))
                },
                confirmButton = { TextButton(onClick = { vm.dismissPrompt(state) }) { Text(stringResource(R.string.action_close)) } },
            )
        is BenchmarkState.Confirm -> {
            val p = state.plan
            ConfirmDialog(
                title = (p.sttCount + p.chatCount + p.localCount).let { n -> pluralStringResource(R.plurals.benchmark_confirm_title, n, n) },
                text = benchmarkConfirmText(p),
                confirmLabel = stringResource(R.string.benchmark_run),
                destructive = false,
                onConfirm = { vm.confirmRun(p) },
                onDismiss = { vm.dismissPrompt(state) },
            )
        }
        is BenchmarkState.OfferInstall -> {
            val p = state.plan
            val mb = p.missing.sumOf { it.sizeMb }
            val names = p.missing.joinToString("\n") { resources.getString(R.string.benchmark_model_line, it.name, it.sizeMb) }
            AlertDialog(
                onDismissRequest = { vm.dismissPrompt(state) },
                title = { Text(pluralStringResource(R.plurals.benchmark_offer_title, p.missing.size, p.missing.size)) },
                text = {
                    Text(stringResource(R.string.benchmark_offer_body, names, mb))
                },
                confirmButton = {
                    TextButton(onClick = { vm.installThenRun(p) }) { Text(stringResource(R.string.benchmark_install, mb)) }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { vm.skipInstall(p) }) { Text(stringResource(R.string.benchmark_skip)) }
                        TextButton(onClick = { vm.dismissPrompt(state) }) { Text(stringResource(R.string.action_cancel)) }
                    }
                },
            )
        }
        else -> Unit
    }
}

@Composable
private fun BenchmarkProgressCard(
    state: BenchmarkState,
    onCancel: () -> Unit,
) {
    val (title, message, cancelling) =
        when (state) {
            is BenchmarkState.Installing -> Triple(stringResource(R.string.benchmark_progress_preparing), state.label, state.cancelling)
            is BenchmarkState.Running -> Triple(stringResource(R.string.benchmark_progress_running), state.message, state.cancelling)
            else -> Triple(stringResource(R.string.benchmark_progress_ready), stringResource(R.string.benchmark_progress_reading), false)
        }
    Column(Modifier.padding(top = 16.dp)) {
        SettingsPanel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (cancelling) stringResource(R.string.benchmark_cancelling) else message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state is BenchmarkState.Installing && state.total > 0) {
                    val installedCd = pluralStringResource(R.plurals.benchmark_installed_cd, state.total, state.done, state.total)
                    LinearProgressIndicator(
                        progress = { state.done.toFloat() / state.total },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = installedCd },
                    )
                } else {
                    val inProgressCd = stringResource(R.string.benchmark_in_progress_cd)
                    LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = inProgressCd })
                }
                if (state !is BenchmarkState.Preparing) {
                    OutlinedButton(onClick = onCancel, enabled = !cancelling) { Text(stringResource(R.string.action_cancel)) }
                }
            }
        }
    }
}

@Composable
private fun BenchmarkReport(
    text: String,
    onClear: () -> Unit,
) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    Column {
        SectionHeader(stringResource(R.string.benchmark_results))
        SettingsPanel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SelectionContainer {
                    Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        copyText(context, "Benchmark", text)
                        copied = true
                    }) { Text(if (copied) stringResource(R.string.benchmark_copied) else stringResource(R.string.benchmark_copy_results)) }
                    TextButton(onClick = onClear) { Text(stringResource(R.string.benchmark_clear_results)) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Diagnostic log (full-screen dialog)
// ---------------------------------------------------------------------------

private fun copyText(
    context: Context,
    label: String,
    text: String,
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiagnosticLogDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var version by remember { mutableIntStateOf(0) }
    var lines by remember { mutableStateOf<List<String>?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    // Newest first. LogStore falls back to its file after a restart, so read it off the main thread.
    LaunchedEffect(version) {
        lines = withContext(Dispatchers.IO) { LogStore.lines(context.applicationContext).asReversed() }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.log_clear_title),
            text = stringResource(R.string.log_clear_body),
            confirmLabel = stringResource(R.string.log_clear),
            destructive = true,
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { LogStore.clear(context.applicationContext) }
                    version++
                    snackbar.showSnackbar(resources.getString(R.string.log_cleared))
                }
            },
            onDismiss = { confirmClear = false },
        )
    }

    // Edge to edge: a dialog window that fits the system windows leaves the
    // dim behind it showing as dark bars over the status and navigation bars.
    // The Scaffold and top bar below pad for the bars themselves.
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.log_title)) },
                        navigationIcon = {
                            IconButton(onClick = onClose) { Icon(AppIcons.Close, contentDescription = stringResource(R.string.log_close_cd)) }
                        },
                        actions = {
                            val current = lines.orEmpty()
                            IconButton(
                                enabled = current.isNotEmpty(),
                                onClick = {
                                    copyText(context, "Verbatide log", SettingsLogic.newestFirst(current.asReversed()))
                                    scope.launch { snackbar.showSnackbar(resources.getString(R.string.history_copied)) }
                                },
                            ) { Icon(AppIcons.ContentCopy, contentDescription = stringResource(R.string.log_copy_cd)) }
                            IconButton(enabled = current.isNotEmpty(), onClick = { confirmClear = true }) {
                                Icon(AppIcons.Delete, contentDescription = stringResource(R.string.log_clear_cd))
                            }
                        },
                    )
                },
            ) { inner ->
                val current = lines
                when {
                    current == null -> Unit
                    current.isEmpty() ->
                        EmptyState(
                            icon = AppIcons.BugReport,
                            title = stringResource(R.string.log_empty_title),
                            body = stringResource(R.string.log_empty_body),
                            modifier = Modifier.padding(inner),
                        )
                    else ->
                        SelectionContainer {
                            LazyColumn(
                                Modifier.fillMaxSize().padding(inner),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                items(current) { line ->
                                    Text(
                                        line,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        modifier = Modifier.padding(vertical = 2.dp),
                                    )
                                }
                            }
                        }
                }
            }
        }
    }
}

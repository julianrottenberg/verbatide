package com.julianrottenberg.verbatide.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
    val usageSummary = remember(tick, checking) { QuotaChecker.describe(prefs) }
    val benchActive = bench is BenchmarkState.Preparing || bench is BenchmarkState.Installing || bench is BenchmarkState.Running

    BenchmarkDialogs(vm, bench)
    if (showLog) DiagnosticLogDialog(onClose = { showLog = false })

    var dailyCheck by com.julianrottenberg.verbatide.ui.rememberBooleanPref(QuotaChecker.KEY_DAILY_CHECK, true)

    ScreenScaffold(title = "Diagnostics", onBack = nav::back, snackbarHostState = snackbar) {
        settingsGroup(
            title = "Providers",
            footer =
                "The daily check sends one tiny request (the word \"ok\") to each provider you use, to notice an empty " +
                    "account or a revoked key before a dictation fails. It never runs in on-device mode with cleanup off.",
            rows =
                listOf(
                    {
                        SwitchRow(
                            "Check usage daily",
                            if (dailyCheck) "On, only for providers in use" else "Off",
                            AppIcons.Timer,
                            checked = dailyCheck,
                        ) { dailyCheck = it }
                    },
                    {
                        SettingsRow(
                            "Check usage now",
                            if (checking) "Checking…" else usageSummary,
                            icon = AppIcons.DataUsage,
                            enabled = !checking,
                            trailing =
                                if (checking) {
                                    {
                                        CircularProgressIndicator(
                                            Modifier
                                                .padding(4.dp)
                                                .semantics { contentDescription = "Checking usage" },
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
                            "Benchmark providers",
                            if (benchActive) "Running. See the progress below" else "Time every key against your own audio",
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
            item(key = "bench-report") { BenchmarkReport(r.asText(), onClear = vm::clearReport) }
        }

        settingsGroup(
            title = "Logs and history",
            rows =
                listOf(
                    {
                        SettingsRow(
                            "Diagnostic log",
                            "Provider attempts, timings and errors",
                            icon = AppIcons.BugReport,
                            showChevron = true,
                        ) { showLog = true }
                    },
                    {
                        SettingsRow(
                            "Dictation history",
                            "See what you dictated, copy it or delete it",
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

@Composable
private fun BenchmarkDialogs(
    vm: DiagnosticsViewModel,
    state: BenchmarkState,
) {
    when (state) {
        BenchmarkState.NoAudio ->
            AlertDialog(
                onDismissRequest = { vm.dismissPrompt(state) },
                title = { Text("No audio to test with") },
                text = {
                    Text(
                        "The benchmark replays one of your own dictations. Turn on \"Keep audio\" " +
                            "in Settings, dictate once, then try again.",
                    )
                },
                confirmButton = { TextButton(onClick = { vm.dismissPrompt(state) }) { Text("OK") } },
            )
        is BenchmarkState.Confirm -> {
            val p = state.plan
            ConfirmDialog(
                title = "Benchmark ${p.sttCount + p.chatCount + p.localCount} providers?",
                text = SettingsLogic.benchmarkConfirmText(p.sttCount, p.chatCount, p.localCount, p.missing.size, p.seconds),
                confirmLabel = "Run",
                destructive = false,
                onConfirm = { vm.confirmRun(p) },
                onDismiss = { vm.dismissPrompt(state) },
            )
        }
        is BenchmarkState.OfferInstall -> {
            val p = state.plan
            val mb = p.missing.sumOf { it.sizeMb }
            val names = p.missing.joinToString("\n") { "· ${it.name} (${it.sizeMb} MB)" }
            AlertDialog(
                onDismissRequest = { vm.dismissPrompt(state) },
                title = { Text("Install ${p.missing.size} model(s) for the benchmark?") },
                text = {
                    Text(
                        "$names\n\nWithout them the on-device comparison only covers what is already on the phone. " +
                            "Total download: $mb MB. Use Wi-Fi if you can.",
                    )
                },
                confirmButton = { TextButton(onClick = { vm.installThenRun(p) }) { Text("Install ($mb MB)") } },
                dismissButton = {
                    Row {
                        TextButton(onClick = { vm.skipInstall(p) }) { Text("Skip") }
                        TextButton(onClick = { vm.dismissPrompt(state) }) { Text("Cancel") }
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
            is BenchmarkState.Installing -> Triple("Preparing models", state.label, state.cancelling)
            is BenchmarkState.Running -> Triple("Benchmarking", state.message, state.cancelling)
            else -> Triple("Getting ready", "Reading your last recording…", false)
        }
    Column(Modifier.padding(top = 16.dp)) {
        SettingsPanel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (cancelling) "Cancelling after the current step…" else message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state is BenchmarkState.Installing && state.total > 0) {
                    LinearProgressIndicator(
                        progress = { state.done.toFloat() / state.total },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "${state.done} of ${state.total} models installed" },
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "In progress" })
                }
                if (state !is BenchmarkState.Preparing) {
                    OutlinedButton(onClick = onCancel, enabled = !cancelling) { Text("Cancel") }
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
        SectionHeader("Benchmark results")
        SettingsPanel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SelectionContainer {
                    Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        copyText(context, "Benchmark", text)
                        copied = true
                    }) { Text(if (copied) "Copied" else "Copy results") }
                    TextButton(onClick = onClear) { Text("Clear results") }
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
            title = "Clear the diagnostic log?",
            text = "This deletes every logged line on this phone. New activity will be logged again.",
            confirmLabel = "Clear log",
            destructive = true,
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { LogStore.clear(context.applicationContext) }
                    version++
                    snackbar.showSnackbar("Log cleared")
                }
            },
            onDismiss = { confirmClear = false },
        )
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    TopAppBar(
                        title = { Text("Diagnostic log") },
                        navigationIcon = {
                            IconButton(onClick = onClose) { Icon(AppIcons.Close, contentDescription = "Close the log") }
                        },
                        actions = {
                            val current = lines.orEmpty()
                            IconButton(
                                enabled = current.isNotEmpty(),
                                onClick = {
                                    copyText(context, "Verbatide log", SettingsLogic.newestFirst(current.asReversed()))
                                    scope.launch { snackbar.showSnackbar("Copied") }
                                },
                            ) { Icon(AppIcons.ContentCopy, contentDescription = "Copy the log") }
                            IconButton(enabled = current.isNotEmpty(), onClick = { confirmClear = true }) {
                                Icon(AppIcons.Delete, contentDescription = "Clear the log")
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
                            title = "Nothing logged yet",
                            body = "Dictate once and provider attempts, timings and errors will show up here.",
                            modifier = Modifier.padding(inner),
                        )
                    else ->
                        SelectionContainer {
                            LazyColumn(
                                Modifier.fillMaxSize().padding(inner),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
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

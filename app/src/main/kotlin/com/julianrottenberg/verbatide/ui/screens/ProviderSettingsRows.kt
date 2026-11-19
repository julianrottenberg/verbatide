package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.ProviderConfig.Purpose
import com.julianrottenberg.verbatide.ProviderHealth
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.components.RadioRow
import com.julianrottenberg.verbatide.ui.components.SectionHeader
import com.julianrottenberg.verbatide.ui.components.SettingsPanel
import com.julianrottenberg.verbatide.ui.components.SettingsRow

// ---------------------------------------------------------------------------
// Layout helper: same look as settingsGroup, but usable inside an item so its
// content can be conditional on live state.
// ---------------------------------------------------------------------------

@Composable
private fun PanelGroup(
    title: String?,
    footer: String? = null,
    rows: List<@Composable () -> Unit>,
) {
    Column {
        if (title != null) SectionHeader(title)
        SettingsPanel {
            rows.forEachIndexed { i, row ->
                if (i > 0) {
                    HorizontalDivider(
                        Modifier.padding(start = 56.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                }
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

// ---------------------------------------------------------------------------
// Provider picker
// ---------------------------------------------------------------------------

internal fun LazyListScope.providerPicker(
    state: ProviderSettingsState,
    advanced: Boolean,
) {
    item(key = "providers-${state.purpose.name}") {
        val tick = state.prefsTick.value
        val providers = if (state.purpose == Purpose.STT) ProviderConfig.sttProviders else ProviderConfig.chatProviders
        val selected = remember(tick) { ProviderConfig.primary(state.prefs, state.purpose) }
        PanelGroup(
            title = stringResource(if (state.purpose == Purpose.STT) R.string.providers_cloud_title else R.string.providers_pick_title),
            footer = stringResource(if (advanced) R.string.providers_picker_footer else R.string.providers_picker_footer_basic),
            rows =
                providers.map { p ->
                    {
                        ProviderRow(
                            state = state,
                            provider = p,
                            selected = p == selected,
                            // Basic: only the chosen provider's key. Another one is chosen first.
                            showKey = advanced || p == selected,
                            subtitle = providerSubtitle(state, p, tick),
                        )
                    }
                },
        )
    }
}

@Composable
private fun ProviderRow(
    state: ProviderSettingsState,
    provider: Provider,
    selected: Boolean,
    showKey: Boolean,
    subtitle: String,
) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.weight(1f)) {
            RadioRow(
                title = provider.displayName,
                subtitle = subtitle,
                selected = selected,
                onSelect = { ProviderConfig.select(state.prefs, state.purpose, provider) },
            )
        }
        if (showKey) {
            IconButton(onClick = { state.dialog = ProviderDialog.Key(provider) }) {
                Icon(AppIcons.Key, contentDescription = stringResource(R.string.providers_set_key_cd, provider.displayName))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Custom endpoint (only while Custom is the first choice)
// ---------------------------------------------------------------------------

internal fun LazyListScope.customEndpoint(state: ProviderSettingsState) {
    item(key = "custom-${state.purpose.name}") {
        val tick = state.prefsTick.value
        val stt = state.purpose == Purpose.STT
        val isCustom = remember(tick) { ProviderConfig.primary(state.prefs, state.purpose) == Provider.CUSTOM }
        if (isCustom) {
            val url = remember(tick) { if (stt) ProviderConfig.customSttUrl(state.prefs) else ProviderConfig.customChatUrl(state.prefs) }
            val model = remember(tick) { if (stt) ProviderConfig.customSttModel(state.prefs) else ProviderConfig.customChatModel(state.prefs) }
            val example = if (stt) "https://api.example.com/v1/audio/transcriptions" else "https://api.example.com/v1/chat/completions"
            PanelGroup(
                title = stringResource(R.string.providers_custom_title),
                footer = stringResource(R.string.providers_custom_footer),
                rows =
                    listOf<@Composable () -> Unit>(
                        {
                            SettingsRow(
                                stringResource(R.string.providers_address),
                                url.ifBlank { stringResource(R.string.providers_address_unset, example) },
                                icon = AppIcons.Language,
                            ) { state.dialog = ProviderDialog.CustomUrl }
                        },
                        {
                            SettingsRow(
                                stringResource(R.string.providers_model_name),
                                model.ifBlank { stringResource(R.string.providers_address_unset, if (stt) "whisper-large-v3" else "llama-3.3-70b-versatile") },
                                icon = AppIcons.Tune,
                            ) { state.dialog = ProviderDialog.CustomModel }
                        },
                    ),
            )
        }
    }
}

internal fun LazyListScope.modelOverride(state: ProviderSettingsState) {
    item(key = "model-${state.purpose.name}") {
        val tick = state.prefsTick.value
        val primary = remember(tick) { ProviderConfig.primary(state.prefs, state.purpose) }
        // Custom has its own model field; fal.ai's model is fixed.
        if (primary != Provider.CUSTOM && !(primary == Provider.FAL && state.purpose == Purpose.STT)) {
            val current = remember(tick) { effectiveModel(state, primary) }
            val default = defaultModel(state, primary)
            val subtitle =
                if (current == default) {
                    stringResource(R.string.providers_model_default, default)
                } else {
                    stringResource(R.string.providers_model_current, current, default)
                }
            PanelGroup(
                title = null,
                rows =
                    listOf<@Composable () -> Unit>(
                        {
                            SettingsRow(
                                stringResource(R.string.providers_model_row, primary.displayName),
                                subtitle,
                                icon = AppIcons.Tune,
                            ) { state.dialog = ProviderDialog.ModelOverride }
                        },
                    ),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Fallback order (D14 / D15 / D16)
// ---------------------------------------------------------------------------

internal fun LazyListScope.fallbackOrder(state: ProviderSettingsState) {
    item(key = "fallback-${state.purpose.name}") {
        val tick = state.prefsTick.value
        val chain = remember(tick) { ProviderConfig.chain(state.prefs, state.purpose) }
        val paused = remember(tick) { chain.filter { ProviderHealth.isBlocked(state.prefs, it, state.purpose) }.toSet() }
        val addable = remember(tick) { state.purpose.eligible().filter { it !in chain } }
        val rows = ArrayList<@Composable () -> Unit>()
        chain.forEachIndexed { i, p ->
            rows +=
                {
                    ChainEntryRow(state, i, p, chain.size, p in paused)
                }
        }
        rows +=
            {
                SettingsRow(
                    stringResource(R.string.providers_add),
                    if (addable.isEmpty()) {
                        stringResource(R.string.providers_add_all_present)
                    } else {
                        stringResource(R.string.providers_add_hint)
                    },
                    icon = AppIcons.Add,
                    enabled = addable.isNotEmpty(),
                ) { state.dialog = ProviderDialog.AddToChain }
            }
        PanelGroup(
            title = stringResource(R.string.providers_fallback_title),
            footer = stringResource(R.string.providers_fallback_footer, state.purposeWord),
            rows = rows,
        )
    }
}

@Composable
private fun ChainEntryRow(
    state: ProviderSettingsState,
    index: Int,
    provider: Provider,
    size: Int,
    paused: Boolean,
) {
    val name = provider.displayName
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            val entry = stringResource(R.string.providers_chain_entry, index + 1, name)
            Text(
                if (paused) stringResource(R.string.providers_chain_paused, entry) else entry,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                if (index == 0) stringResource(R.string.providers_chain_first) else stringResource(R.string.providers_chain_next),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (paused) {
                // Topped up the account or fixed the key elsewhere: no need to
                // wait out the day.
                TextButton(
                    onClick = { ProviderHealth.clear(state.prefs, provider, state.purpose) },
                    contentPadding = PaddingValues(horizontal = 0.dp),
                ) { Text(stringResource(R.string.providers_chain_retry)) }
            }
        }
        IconButton(
            onClick = { ProviderConfig.moveInChain(state.prefs, state.purpose, provider, -1) },
            enabled = index > 0,
        ) { Icon(AppIcons.ArrowUpward, contentDescription = stringResource(R.string.providers_move_up_cd, name)) }
        IconButton(
            onClick = { ProviderConfig.moveInChain(state.prefs, state.purpose, provider, 1) },
            enabled = index < size - 1,
        ) { Icon(AppIcons.ArrowDownward, contentDescription = stringResource(R.string.providers_move_down_cd, name)) }
        IconButton(
            onClick = { ProviderConfig.removeFromChain(state.prefs, state.purpose, provider) },
            enabled = size > 1,
        ) { Icon(AppIcons.Close, contentDescription = stringResource(R.string.providers_remove_cd, name)) }
    }
}

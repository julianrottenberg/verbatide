package com.julianrottenberg.verbatide.ui.components

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.AdvancedSettings
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.rememberBooleanPref

/**
 * Whether the advanced settings are shown: the persisted switch that every
 * screen with hidden controls reads. Changing it on one screen changes it
 * everywhere, because they all follow the same preference.
 */
@Composable
fun rememberShowAdvanced() = rememberBooleanPref(AdvancedSettings.KEY_SHOW, AdvancedSettings.DEF_SHOW)

/**
 * The "Show advanced settings" switch. Its name stays the same in both states, so TalkBack
 * reads one control whose state changes, not a label that turns into another one.
 */
@Composable
fun AdvancedSwitchRow(
    shown: Boolean,
    onChange: (Boolean) -> Unit,
) {
    SwitchRow(
        title = stringResource(R.string.advanced_switch),
        icon = AppIcons.Tune,
        checked = shown,
        onCheckedChange = onChange,
    )
}

/** [AdvancedSwitchRow] as the last panel of a screen's list. */
fun LazyListScope.advancedSwitch(
    shown: Boolean,
    onChange: (Boolean) -> Unit,
) {
    item(key = "advanced-switch") {
        SettingsPanel(Modifier.padding(top = 24.dp)) { AdvancedSwitchRow(shown, onChange) }
    }
}

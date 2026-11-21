package com.julianrottenberg.verbatide.ui.screens

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.BubbleLook
import com.julianrottenberg.verbatide.BubbleView
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ToneManager
import com.julianrottenberg.verbatide.VoiceCommands
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SliderRow
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import com.julianrottenberg.verbatide.ui.rememberBooleanPref
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun PersonalizeScreen(nav: AppNav) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val prefs = rememberMainPrefs()
    val tick by rememberPrefsTick(prefs)
    var voiceCommands by rememberBooleanPref(VoiceCommands.KEY_ENABLED, VoiceCommands.DEF_ENABLED)
    // Re-read on every settings change, so an import shows at once.
    val bubbleSize = remember(tick) { BubbleLook.sizePct(prefs) }
    val bubbleTransparency = remember(tick) { BubbleLook.transparencyPct(prefs) }
    var haptics by rememberBooleanPref(AppPrefs.KEY_HAPTICS, true)
    // Counts are recomputed on every settings change, so they never go stale.
    // The dictionary is a file: it is read off the main thread, and the row
    // shows the hint until the count is in.
    val dictionaryCount by produceState<Int?>(null, tick, context) {
        value = withContext(Dispatchers.IO) { DictionaryManager.load(context).size }
    }
    val dictionarySummary =
        remember(tick, dictionaryCount) {
            val n = dictionaryCount ?: 0
            val on = DictionaryManager.enabled(prefs)
            when {
                n == 0 -> resources.getString(R.string.personalize_dictionary_hint)
                !on -> resources.getQuantityString(R.plurals.personalize_entries_off, n, n)
                else -> resources.getQuantityString(R.plurals.personalize_entries, n, n)
            }
        }
    val tonesSummary =
        remember(tick, context) {
            val n = ToneManager.mappings(context).size
            if (n == 0) {
                resources.getString(R.string.personalize_tones_hint)
            } else {
                resources.getQuantityString(R.plurals.personalize_apps_with_tone, n, n)
            }
        }

    ScreenScaffold(title = stringResource(R.string.personalize_title), onBack = nav::back) {
        settingsGroup(
            title = null,
            key = "personalize",
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SettingsRow(
                            stringResource(R.string.personalize_dictionary),
                            dictionarySummary,
                            AppIcons.MenuBook,
                            showChevron = true,
                        ) { nav.open(Routes.DICTIONARY) }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.personalize_tones),
                            tonesSummary,
                            AppIcons.Palette,
                            showChevron = true,
                        ) { nav.open(Routes.TONES) }
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.personalize_voice_title),
            footer = resources.getString(R.string.personalize_voice_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            stringResource(R.string.personalize_voice_row),
                            if (voiceCommands) stringResource(R.string.toggle_on) else stringResource(R.string.toggle_off),
                            AppIcons.RecordVoiceOver,
                            checked = voiceCommands,
                        ) { voiceCommands = it }
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.personalize_bubble_title),
            footer = resources.getString(R.string.personalize_bubble_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    { BubblePreview(bubbleSize, bubbleTransparency) },
                    {
                        SliderRow(
                            title = stringResource(R.string.personalize_bubble_size),
                            valueText = stringResource(R.string.personalize_bubble_percent, bubbleSize),
                            value = bubbleSize,
                            range = BubbleLook.MIN_SIZE..BubbleLook.MAX_SIZE,
                            step = BubbleLook.STEP,
                            icon = AppIcons.Mic,
                        ) { BubbleLook.setSize(prefs, it) }
                    },
                    {
                        SliderRow(
                            title = stringResource(R.string.personalize_bubble_transparency),
                            valueText = stringResource(R.string.personalize_bubble_percent, bubbleTransparency),
                            value = bubbleTransparency,
                            range = 0..BubbleLook.MAX_TRANSPARENCY,
                            step = BubbleLook.STEP,
                            subtitle = stringResource(R.string.personalize_bubble_transparency_sub),
                            icon = AppIcons.Visibility,
                        ) { BubbleLook.setTransparency(prefs, it) }
                    },
                    {
                        SwitchRow(
                            stringResource(R.string.personalize_bubble_haptics),
                            stringResource(R.string.personalize_bubble_haptics_sub),
                            AppIcons.GraphicEq,
                            checked = haptics,
                        ) { haptics = it }
                    },
                ),
        )
    }
}

/**
 * The real bubble drawing at the chosen size and transparency, over a few
 * lines that stand in for an app's text. The overlay only appears while a
 * text field has focus, so without this the settings could not be judged
 * here. Decorative for TalkBack: the sliders say the values.
 */
@Composable
private fun BubblePreview(
    sizePct: Int,
    transparencyPct: Int,
) {
    val lines = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            // Tall enough for the largest size, so the screen does not jump while dragging.
            .height((BubbleView.VIEW_DP * BubbleLook.MAX_SIZE / 100).dp)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.CenterEnd,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (fraction in listOf(0.92f, 0.78f, 0.96f, 0.64f, 0.85f)) {
                Box(Modifier.fillMaxWidth(fraction).height(10.dp).clip(RoundedCornerShape(5.dp)).background(lines))
            }
        }
        AndroidView(
            factory = { ctx ->
                BubbleView(ctx).apply {
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
            },
            update = { it.idleAlpha = BubbleLook.alphaFor(transparencyPct) },
            modifier = Modifier.size((BubbleView.VIEW_DP * sizePct / 100f).dp),
        )
    }
}

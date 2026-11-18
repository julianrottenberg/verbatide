package com.julianrottenberg.verbatide.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.BuildConfig
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup

private const val REPO = "https://git.julianrottenberg.com/julianrottenberg/verbatide"

@Composable
fun AboutScreen(nav: AppNav) {
    val context = LocalContext.current
    ScreenScaffold(title = "About", onBack = nav::back) {
        item(key = "intro") {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                Text("Verbatide ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Push-to-talk dictation for any text field. Your words, verbatim: transcribed on your phone or by the " +
                        "provider you choose, tidied only as much as you allow.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        settingsGroup(
            title = "Project",
            key = "project",
            rows =
                listOf(
                    { SettingsRow("Source code", "git.julianrottenberg.com", AppIcons.Code, trailing = null) { open(context, REPO) } },
                    { SettingsRow("Releases", "Download the latest APK", AppIcons.Download) { open(context, "$REPO/releases") } },
                    { SettingsRow("Report a problem", "Open an issue", AppIcons.BugReport) { open(context, "$REPO/issues") } },
                    {
                        SettingsRow("Privacy", "What leaves your phone and when", AppIcons.Shield) {
                            open(context, "$REPO/src/branch/main/PRIVACY.md")
                        }
                    },
                ),
        )
        settingsGroup(
            title = "Credits",
            key = "credits",
            footer =
                "Built on Phone Whisper by kafkasl. On-device speech recognition by sherpa-onnx (Apache 2.0) and " +
                    "ONNX Runtime (MIT). Also uses AndroidX, Jetpack Compose and Material icons (Apache 2.0), " +
                    "OkHttp (Apache 2.0), Apache Commons Compress (Apache 2.0) and Tink (Apache 2.0).",
            rows =
                listOf(
                    {
                        SettingsRow("Phone Whisper", "The project Verbatide is forked from", AppIcons.OpenInNew) {
                            open(context, "https://github.com/kafkasl/phone-whisper")
                        }
                    },
                    {
                        SettingsRow("sherpa-onnx", "On-device speech recognition", AppIcons.OpenInNew) {
                            open(context, "https://github.com/k2-fsa/sherpa-onnx")
                        }
                    },
                ),
        )
    }
}

private fun open(
    context: Context,
    url: String,
) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        // No browser; nothing sensible to do beyond not crashing.
    }
}

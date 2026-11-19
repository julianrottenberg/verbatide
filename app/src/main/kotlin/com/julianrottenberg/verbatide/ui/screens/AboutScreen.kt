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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.BuildConfig
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup

private const val REPO = "https://git.julianrottenberg.com/julianrottenberg/verbatide"

@Composable
fun AboutScreen(nav: AppNav) {
    val context = LocalContext.current
    val resources = LocalResources.current
    ScreenScaffold(title = stringResource(R.string.about_title), onBack = nav::back) {
        item(key = "intro") {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.about_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        settingsGroup(
            title = resources.getString(R.string.about_project),
            key = "project",
            rows =
                listOf<@Composable () -> Unit>(
                    { SettingsRow(stringResource(R.string.about_source), "git.julianrottenberg.com", AppIcons.Code, trailing = null) { open(context, REPO) } },
                    {
                        SettingsRow(stringResource(R.string.about_releases), stringResource(R.string.about_releases_sub), AppIcons.Download) {
                            open(context, "$REPO/releases")
                        }
                    },
                    {
                        SettingsRow(stringResource(R.string.about_report), stringResource(R.string.about_report_sub), AppIcons.BugReport) {
                            open(context, "$REPO/issues")
                        }
                    },
                    {
                        SettingsRow(stringResource(R.string.about_privacy), stringResource(R.string.about_privacy_sub), AppIcons.Shield) {
                            open(context, "$REPO/src/branch/main/PRIVACY.md")
                        }
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.about_credits),
            key = "credits",
            footer = resources.getString(R.string.about_credits_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SettingsRow(
                            stringResource(R.string.about_phone_whisper),
                            stringResource(R.string.about_phone_whisper_sub),
                            AppIcons.OpenInNew,
                        ) {
                            open(context, "https://github.com/kafkasl/phone-whisper")
                        }
                    },
                    {
                        SettingsRow(stringResource(R.string.about_sherpa), stringResource(R.string.about_sherpa_sub), AppIcons.OpenInNew) {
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

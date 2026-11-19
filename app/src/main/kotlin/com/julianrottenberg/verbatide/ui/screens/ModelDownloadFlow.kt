package com.julianrottenberg.verbatide.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.Model
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog

/**
 * How a tap on "Download" becomes a download, for Home's one-tap setup and the
 * model list alike. Nothing downloads without a tap. [request] asks first
 * when [alwaysAsk] is set or the connection is metered, and otherwise starts
 * at once; the model list always asks, Home asks only on a metered connection.
 */
@Stable
class ModelDownloadFlow internal constructor(
    private val start: (Model) -> Unit,
    private val metered: () -> Boolean,
) {
    /** The model whose size and connection the user is being asked about. */
    var pending by mutableStateOf<Model?>(null)
        internal set

    fun request(
        model: Model,
        alwaysAsk: Boolean,
    ) {
        if (alwaysAsk || metered()) pending = model else start(model)
    }

    internal fun confirm(model: Model) = start(model)

    internal fun dismiss() {
        pending = null
    }

    internal fun isMetered(): Boolean = metered()
}

/**
 * A [ModelDownloadFlow] that downloads through [vm], with its confirmation
 * dialog. A download runs in a foreground service with a progress
 * notification; on Android 13+ that needs permission, asked for once when the
 * first download starts, and the download runs either way.
 */
@Composable
fun rememberModelDownloadFlow(vm: TranscriptionViewModel): ModelDownloadFlow {
    val context = LocalContext.current
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val flow =
        remember(vm, context) {
            ModelDownloadFlow(
                start = { model ->
                    vm.download(model)
                    askForNotificationsOnce(context) { permission -> notificationPermission.launch(permission) }
                },
                metered = { isActiveNetworkMetered(context) },
            )
        }
    flow.pending?.let { m ->
        ConfirmDialog(
            title = stringResource(R.string.transcription_download_title, m.name),
            text =
                if (flow.isMetered()) {
                    stringResource(R.string.transcription_download_metered, m.sizeMb)
                } else {
                    stringResource(R.string.transcription_download_wifi, m.sizeMb)
                },
            confirmLabel = stringResource(R.string.transcription_download),
            destructive = false,
            icon = AppIcons.Download,
            onConfirm = { flow.confirm(m) },
            onDismiss = flow::dismiss,
        )
    }
    return flow
}

private fun askForNotificationsOnce(
    context: Context,
    ask: (permission: String) -> Unit,
) {
    if (Build.VERSION.SDK_INT < 33) return
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
    val prefs = AppPrefs.of(context)
    if (prefs.getBoolean(AppPrefs.KEY_ASKED_NOTIFICATIONS, false)) return
    prefs.edit().putBoolean(AppPrefs.KEY_ASKED_NOTIFICATIONS, true).apply()
    ask(Manifest.permission.POST_NOTIFICATIONS)
}

/** True when the active network charges by the byte. Cheap and non-blocking. */
internal fun isActiveNetworkMetered(context: Context): Boolean =
    try {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered == true
    } catch (_: Exception) {
        false
    }

package com.julianrottenberg.verbatide

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat

/**
 * Keeps the process alive while a model downloads. A first download is
 * 100-465 MB; without a foreground service Android may kill the app as soon
 * as the user switches away (for example to turn on the accessibility
 * service), and the download would only continue after they came back.
 *
 * It does no downloading itself: [ModelDownloader] runs the job and starts
 * this service; the service attaches to the job to show its progress and
 * stops itself when no download is left. If Android refuses to start it,
 * the download still runs, just without that protection.
 */
class ModelDownloadService : Service() {
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // Last progress shown per download (percent, when), to throttle the notification.
    private val lastShown = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Long>>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val archive = intent?.getStringExtra(EXTRA_ARCHIVE)
        val model = MODEL_CATALOG.firstOrNull { it.archive == archive }
        if (model == null) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        startInForeground(notification(model, null))
        active += model.archive
        // Attach to the running job; when it has already finished, stop.
        val attached =
            ModelDownloader.attach(model) { state ->
                when (state) {
                    is DownloadState.Downloading -> {
                        // Only when the percentage moves, and at most twice a
                        // second: progress arrives several times a second, and
                        // Android drops ("sheds") updates that come faster.
                        val percent = (state.progress * 100).toInt()
                        val now = android.os.SystemClock.elapsedRealtime()
                        val last = lastShown[model.archive]
                        if (last == null || (percent != last.first && now - last.second >= 500L)) {
                            lastShown[model.archive] = percent to now
                            notify(notification(model, percent))
                        }
                    }
                    DownloadState.Extracting -> notify(notification(model, null))
                    DownloadState.Done, is DownloadState.Error -> {
                        lastShown.remove(model.archive)
                        active -= model.archive
                        stopIfIdle()
                    }
                }
            }
        if (!attached) {
            active -= model.archive
            stopIfIdle()
        }
        return START_NOT_STICKY
    }

    // Android 15 limits dataSync services; a download that long has stalled.
    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        stopSelf()
    }

    private fun stopIfIdle() {
        if (active.isNotEmpty()) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startInForeground(n: Notification) {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            n,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
    }

    private fun notify(n: Notification) {
        val nm = getSystemService(NotificationManager::class.java)
        // Progress updates only where notifications are allowed; the service
        // keeps running either way.
        if (!nm.areNotificationsEnabled()) return
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    private fun notification(
        model: Model,
        percent: Int?,
    ): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.download_channel_name), NotificationManager.IMPORTANCE_LOW),
            )
        }
        return Notification
            .Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.download_notification_title, model.name))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent ?: 0, percent == null)
            .build()
    }

    companion object {
        private const val CHANNEL = "model_downloads"
        private const val NOTIFICATION_ID = 7201
        private const val EXTRA_ARCHIVE = "archive"

        /** Called by [ModelDownloader] when a download starts. Never throws. */
        fun start(
            ctx: Context,
            model: Model,
        ) {
            runCatching {
                ctx.startForegroundService(Intent(ctx, ModelDownloadService::class.java).putExtra(EXTRA_ARCHIVE, model.archive))
            }.onFailure { LogStore.add("model", "Could not keep the download in the foreground: ${it.javaClass.simpleName}") }
        }
    }
}

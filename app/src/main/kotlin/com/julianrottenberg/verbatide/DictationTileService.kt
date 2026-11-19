package com.julianrottenberg.verbatide

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile: a second way to start and stop dictation without the
 * floating bubble (one-handed use, Switch Access, or apps where the bubble
 * sits over something). Tapping it while the accessibility service is off
 * opens Verbatide so the user can turn it on.
 */
class DictationTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val service = WhisperAccessibilityService.instance
        val state = service?.currentState
        // Active (highlighted) while a dictation is running, so the tile
        // itself shows that the microphone is on.
        tile.state = if (state == null || state == WhisperAccessibilityService.State.IDLE) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.label = getString(R.string.qs_tile_label)
        tile.subtitle =
            when (state) {
                null -> getString(R.string.tile_subtitle_off)
                WhisperAccessibilityService.State.IDLE -> getString(R.string.tile_subtitle_running)
                WhisperAccessibilityService.State.RECORDING -> getString(R.string.tile_subtitle_recording)
                WhisperAccessibilityService.State.TRANSCRIBING -> getString(R.string.tile_subtitle_working)
            }
        tile.contentDescription =
            when (state) {
                null -> getString(R.string.tile_cd_off)
                WhisperAccessibilityService.State.RECORDING -> getString(R.string.tile_cd_recording)
                else -> getString(R.string.tile_cd_running)
            }
        tile.updateTile()
    }

    companion object {
        /** Asks the system to re-read the tile (it calls onStartListening if it is visible). */
        fun refresh(ctx: android.content.Context) {
            runCatching {
                requestListeningState(ctx, android.content.ComponentName(ctx, DictationTileService::class.java))
            }
        }
    }

    override fun onClick() {
        super.onClick()
        val service = WhisperAccessibilityService.instance
        if (service != null) {
            // The tile is reachable from the lock screen; dictating there
            // could type into whatever the lock screen shows. Ask to unlock
            // first.
            if (isLocked) unlockAndRun { service.toggleFromShortcut(fromQuickSettings = true) } else service.toggleFromShortcut(fromQuickSettings = true)
            return
        }
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}

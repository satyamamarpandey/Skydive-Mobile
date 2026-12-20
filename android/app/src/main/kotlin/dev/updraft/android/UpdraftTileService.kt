package dev.updraft.android

import android.app.Service
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.updraft.android.service.KillActions

/**
 * The Quick Settings tile: the kill switch of docs/NATIVE-APPS-SPEC.md 4.6 rule 5. A tap switches the whole agent off (stops a run, closes the
 * microphone, makes the service dormant). It never switches anything on and never starts a run (A14): turning Updraft on again is done by
 * touch in the app.
 *
 * This service also receives the two notification actions of [dev.updraft.android.service.KillNotifications] (`PendingIntent.getService`, so the
 * manifest has no receiver). The system permission on the service keeps every other app from sending them. Only the intent's action is read,
 * and only to end something: there is no extra, no data and no text to carry.
 */
class UpdraftTileService : TileService() {
    override fun onStartListening() {
        refresh()
    }

    override fun onClick() {
        UpdraftAccessibilityService.controls?.off()
        refresh()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            KillActions.STOP -> UpdraftAccessibilityService.controls?.stop()
            KillActions.END_HANDS_FREE -> (application as? UpdraftApplication)?.container?.handsFree?.endNow()
            else -> Unit
        }
        return Service.START_NOT_STICKY
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val on = UpdraftAccessibilityService.controls?.awake?.invoke() == true
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}

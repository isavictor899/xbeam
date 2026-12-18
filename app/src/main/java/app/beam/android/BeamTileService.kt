package app.beam.android

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: one tap to start sharing (opens Beam), tap again to stop. */
class BeamTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            val on = BeamService.instance != null
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) subtitle = if (on) "Sharing" else "Off"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val svc = BeamService.instance
        if (svc != null) {
            svc.shutdown()
            onStartListening()
            return
        }
        val open = Intent(this, MainActivity::class.java)
            .putExtra("route", "connect")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }
}

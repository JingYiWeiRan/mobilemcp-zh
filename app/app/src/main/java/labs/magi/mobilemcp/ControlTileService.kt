package labs.magi.mobilemcp

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile "Muse 控制": one pull-down tap takes the phone back
 * from Muse (or hands it over again) without opening the app — the answer
 * to "the app is in the background, how do I stop/continue Muse".
 * State mirrors [Prefs.takeover] via [TakeoverController].
 */
class ControlTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        super.onClick()
        TakeoverController.toggle(this)
        render()
    }

    private fun render() {
        val tile = qsTile ?: return
        val takeover = Prefs.takeover(this)
        tile.label = "Muse 控制"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = TakeoverState.tileSubtitle(takeover)
        tile.contentDescription =
            if (takeover) "已接管，Muse 停手。点按交还 Muse" else "Muse 可控制。点按接管，让 Muse 停手"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_muse)
        // ACTIVE (highlighted) while the owner has taken over, so the tile
        // reads as "Muse is stopped" at a glance.
        tile.state = if (takeover) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}

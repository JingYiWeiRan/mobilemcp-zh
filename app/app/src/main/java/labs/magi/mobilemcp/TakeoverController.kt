package labs.magi.mobilemcp

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.TileService

/** Pure takeover state/label logic, unit-tested without Android. */
object TakeoverState {
    fun toggled(current: Boolean): Boolean = !current
    fun tileSubtitle(takeover: Boolean): String =
        if (takeover) "已接管 · 智能体停手" else "智能体可控制"
    fun capsuleText(takeover: Boolean, intent: String): String =
        if (takeover) "你已接管" else intent
    /** Label of the button beside the capsule: take over while the agent drives, hand back while taken over. */
    fun buttonText(takeover: Boolean): String = if (takeover) "交还" else "接管"
}

/**
 * Single entry point for user takeover / hand-back, shared by the button
 * beside the capsule, the app UI, the Quick Settings tile and the notification
 * actions, so every surface always agrees. State lives in [Prefs]; this
 * fans a change out to the overlay capsule, the notifications and the tile.
 */
object TakeoverController {
    const val ACTION_TAKEOVER = "labs.magi.mobilemcp.action.TAKEOVER"
    const val ACTION_HANDBACK = "labs.magi.mobilemcp.action.HANDBACK"

    fun set(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        val changed = Prefs.takeover(app) != on
        Prefs.setTakeover(app, on)
        if (on) ControlGate.endSession()
        if (changed) {
            // Push the change to the agent via the hub; queue it if offline so
            // the owner never has to announce takeover/hand-back in chat.
            val event = if (on) "takeover_on" else "takeover_off"
            val sent = MobileAccessibilityService.instance?.hub?.sendEvent(event) ?: false
            if (!sent) Prefs.setPendingTakeoverEvent(app, event)
        }
        // Overlay capsule + cursor + intent notification live in the service.
        MobileAccessibilityService.instance?.indicator?.applyTakeover(on)
        // Persistent status notification works even if the accessibility
        // service is off, so the owner can always hand back from the shade.
        StatusNotification.refresh(app)
        refreshTile(app)
    }

    fun toggle(ctx: Context): Boolean {
        val on = TakeoverState.toggled(Prefs.takeover(ctx))
        set(ctx, on)
        return on
    }

    fun refreshTile(ctx: Context) {
        try {
            TileService.requestListeningState(
                ctx,
                ComponentName(ctx, ControlTileService::class.java),
            )
        } catch (e: Exception) {
            // Tile not added / QS unavailable; nothing to refresh.
        }
    }
}

/** Notification action buttons ("接管" / "交还控制") land here. */
class TakeoverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            TakeoverController.ACTION_TAKEOVER -> TakeoverController.set(context, true)
            TakeoverController.ACTION_HANDBACK -> TakeoverController.set(context, false)
        }
    }
}

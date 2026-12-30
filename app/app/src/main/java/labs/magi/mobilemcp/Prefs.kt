package labs.magi.mobilemcp

import android.content.Context
import android.os.Build
import java.util.UUID

object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("mobilemcp", Context.MODE_PRIVATE)

    fun hubUrl(ctx: Context): String = p(ctx).getString("hubUrl", "") ?: ""
    fun name(ctx: Context): String = p(ctx).getString("name", "") ?: ""
    fun token(ctx: Context): String = p(ctx).getString("token", "") ?: ""
    fun autoConnect(ctx: Context): Boolean = p(ctx).getBoolean("autoConnect", true)

    fun commandsAllowed(ctx: Context): Boolean = p(ctx).getBoolean("commandsAllowed", false)
    fun setCommandsAllowed(ctx: Context, value: Boolean) { p(ctx).edit().putBoolean("commandsAllowed", value).apply() }

    fun otpAllowed(ctx: Context): Boolean = p(ctx).getBoolean("otpAllowed", false)
    fun setOtpAllowed(ctx: Context, value: Boolean) { p(ctx).edit().putBoolean("otpAllowed", value).apply() }

    /** Forward OTP notifications to the agent as hub events. Owner-requested, default on; still requires otpAllowed. */
    fun otpForward(ctx: Context): Boolean = p(ctx).getBoolean("otpForward", true)
    fun setOtpForward(ctx: Context, value: Boolean) { p(ctx).edit().putBoolean("otpForward", value).apply() }

    /** User takeover: while true the Dispatcher rejects every control action. Persists across restarts until handed back. */
    fun takeover(ctx: Context): Boolean = p(ctx).getBoolean("takeover", false)
    fun setTakeover(ctx: Context, value: Boolean) { p(ctx).edit().putBoolean("takeover", value).apply() }

    /** Takeover event waiting for a hub connection (toggle happened while disconnected). */
    fun pendingTakeoverEvent(ctx: Context): String = p(ctx).getString("pendingTakeoverEvent", "") ?: ""
    fun setPendingTakeoverEvent(ctx: Context, value: String) { p(ctx).edit().putString("pendingTakeoverEvent", value).apply() }

    /** Control mode: false = 允许 (agent controls freely, default), true = 询问
     * (first control action of a session asks in the island). */
    fun controlAsk(ctx: Context): Boolean = p(ctx).getBoolean("controlAsk", false)
    fun setControlAsk(ctx: Context, value: Boolean) { p(ctx).edit().putBoolean("controlAsk", value).apply() }

    fun backgroundOnly(ctx: Context): Boolean = p(ctx).getBoolean("backgroundOnly", false)
    fun setBackgroundOnly(ctx: Context, value: Boolean) { p(ctx).edit().putBoolean("backgroundOnly", value).apply() }

    /**
     * One-time migration to the owner-tuned island defaults (height 30dp,
     * offsetY 6dp, v0.6.18): values still at the old defaults (auto height
     * 0 / offsetY 0, or unset) move to the new defaults; anything the owner
     * tuned by hand is left alone. The marker stops a later explicit
     * "auto"/0 choice from being migrated again.
     */
    private fun ensureIslandDefaults(ctx: Context) {
        val prefs = p(ctx)
        if (prefs.getBoolean("islandDefaultsV3", false)) return
        val e = prefs.edit().putBoolean("islandDefaultsV2", true).putBoolean("islandDefaultsV3", true)
        // v0.6.20: V2 marker could be set while height was manual, then auto
        // (0) stuck. Unless owner explicitly tapped 自动 after this version
        // (islandHeightAutoExplicit), auto migrates to default 30dp.
        if (prefs.getInt("islandHeightDp", 0) == 0 && !prefs.getBoolean("islandHeightAutoExplicit", false)) {
            e.putInt("islandHeightDp", IslandPosition.DEFAULT_HEIGHT_DP)
        }
        if (prefs.getInt("islandOffsetY", 0) == 0) {
            e.putInt("islandOffsetY", IslandPosition.DEFAULT_OFFSET_Y_DP)
        }
        e.apply()
    }

    /** Fake-island calibration offsets in dp, relative to the cutout/status-bar centre. */
    fun islandOffsetX(ctx: Context): Int = p(ctx).getInt("islandOffsetX", 0).coerceIn(-120, 120)
    fun islandOffsetY(ctx: Context): Int {
        ensureIslandDefaults(ctx)
        return p(ctx).getInt("islandOffsetY", IslandPosition.DEFAULT_OFFSET_Y_DP).coerceIn(-40, 80)
    }
    /** Fake-island height in dp; 0 = auto (derived from status-bar height), default 30. */
    fun islandHeightDp(ctx: Context): Int {
        ensureIslandDefaults(ctx)
        return p(ctx).getInt("islandHeightDp", IslandPosition.DEFAULT_HEIGHT_DP)
            .let { if (it == 0) 0 else it.coerceIn(20, 44) }
    }
    fun setIslandHeightDp(ctx: Context, value: Int) {
        p(ctx).edit().putInt("islandHeightDp", if (value == 0) 0 else value.coerceIn(20, 44))
            .putBoolean("islandHeightAutoExplicit", value == 0).apply()
    }

    fun setIslandOffset(ctx: Context, x: Int, y: Int) {
        p(ctx).edit()
            .putInt("islandOffsetX", x.coerceIn(-120, 120))
            .putInt("islandOffsetY", y.coerceIn(-40, 80))
            .apply()
    }

    /** Stable per-install identity sent in the hello; the hub keys reconnects on it. */
    fun deviceId(ctx: Context): String {
        val existing = p(ctx).getString("deviceId", null)
        if (!existing.isNullOrEmpty()) return existing
        val id = UUID.randomUUID().toString().replace("-", "")
        p(ctx).edit().putString("deviceId", id).apply()
        return id
    }

    fun displayName(ctx: Context): String = name(ctx).ifBlank { Build.MODEL ?: "Android" }

    fun save(ctx: Context, hubUrl: String, name: String, token: String, autoConnect: Boolean) {
        p(ctx).edit().putString("hubUrl", hubUrl.trim()).putString("name", name.trim()).putString("token", token.trim()).putBoolean("autoConnect", autoConnect).apply()
    }
}

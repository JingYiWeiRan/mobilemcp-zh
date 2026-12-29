package labs.magi.mobilemcp

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/** Pure connection-status logic for the persistent shade notification, unit-tested without Android. */
object StatusNotificationState {
    enum class Mode { DISCONNECTED, IDLE, CONTROLLING, TAKEOVER }

    fun mode(connected: Boolean, takeover: Boolean, controlling: Boolean): Mode = when {
        takeover -> Mode.TAKEOVER
        controlling -> Mode.CONTROLLING
        connected -> Mode.IDLE
        else -> Mode.DISCONNECTED
    }

    fun title(mode: Mode, intent: String): String = when (mode) {
        Mode.TAKEOVER -> "你已接管，Muse 已停手"
        Mode.CONTROLLING -> intent.ifBlank { "操作手机" }
        Mode.IDLE -> "Muse 已连接 · 待命"
        Mode.DISCONNECTED -> "Muse 未连接"
    }

    fun text(mode: Mode): String = when (mode) {
        Mode.TAKEOVER -> "Muse 的操作指令会被拒绝，直到你交还控制"
        Mode.CONTROLLING -> "Muse 正在操作"
        Mode.IDLE -> "暂无操作；点「接管」可随时让 Muse 停手"
        Mode.DISCONNECTED -> "打开 App 检查连接"
    }

    /** Shade action button: 接管 unless already taken over, then 交还. */
    fun actionLabel(mode: Mode): String =
        if (mode == Mode.TAKEOVER) "交还控制" else "接管（让 Muse 停手）"
}

/**
 * Persistent silent shade notification carrying the connection status, so
 * the owner can always see (and stop/continue Muse) from the notification
 * shade without any always-on floating window. One ongoing notification,
 * updated in place on every state change: 未连接 / 已连接·待命 /
 * 操作中（当前意图）/ 你已接管， always with a 接管/交还 action button and
 * tap-to-open-app. Channel is silent (no sound/vibration/badge).
 *
 * While controlling, the same notification also carries the full vivo
 * 原子岛 (OriginIsland / "Super Island") extras payload, best effort —
 * the temporary overlay capsule stays the guaranteed indicator. The wire
 * format follows the protocol documented by the MIT-licensed
 * cameleonnbss/originos-toolkit (docs/ORIGINISLAND.md), itself a port of
 * CunnyPlayground's originos-experimental sender: operation 0=show /
 * 2=unmount, template=1, scene="TRAIN", baseInfos + capsule + infos +
 * shortInfos + island (leftTemplate=1, rightTemplate=6 capsule) bundles,
 * plus a reflective setSuperXInfosSceneList registration before posting,
 * exactly as vivo's own clients do. Earlier attempts that sent only the
 * capsule sub-bundle, or scene/template without the infos/island
 * bundles, never rendered on the owner's vivo. Needs POST_NOTIFICATIONS
 * on Android 13+; without it this silently does nothing.
 */
object StatusNotification {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var controlling = false
    private var capsuleActive = false
    private var pendingIntent: String? = null
    private var lastIntent: String = "操作手机"
    private var lastPostedAt = 0L
    private var appCtx: Context? = null
    private val postRunnable = Runnable { appCtx?.let { post(it) } }

    /** A control action arrived: show 操作中 + [intent]. Safe from any thread; updates are coalesced. */
    fun showIntent(ctx: Context, intent: String) {
        val app = ctx.applicationContext
        handler.post {
            appCtx = app
            controlling = true
            pendingIntent = intent
            lastIntent = intent
            val wait = THROTTLE_MS - (System.currentTimeMillis() - lastPostedAt)
            handler.removeCallbacks(postRunnable)
            if (!capsuleActive || wait <= 0) post(app) else handler.postDelayed(postRunnable, wait)
        }
    }

    /** Control actions stopped: fall back to 待命/未连接/接管 status. Safe from any thread. */
    fun endControl(ctx: Context) {
        val app = ctx.applicationContext
        handler.post {
            appCtx = app
            handler.removeCallbacks(postRunnable)
            pendingIntent = null
            controlling = false
            post(app)
        }
    }

    /** Re-post with the current connection/takeover state. Safe from any thread. */
    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        handler.post {
            appCtx = app
            if (Prefs.takeover(app)) controlling = false
            post(app)
        }
    }

    /**
     * 「验证码已转发」as a plain silent shade notification — never the top
     * pill, which would cover the real island showing the code. No superx
     * extras, auto-dismisses; act only, never the code.
     */
    fun showForwarded(ctx: Context, app: String, sent: Boolean) {
        val appCtx = ctx.applicationContext
        handler.post {
            if (!permitted(appCtx)) return@post
            try {
                val nm = appCtx.getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(
                    NotificationChannel(
                        FORWARD_CHANNEL_ID, "验证码转发提示",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "验证码转发给 Muse 后在通知栏提示，不遮挡原子岛"
                        setShowBadge(false)
                        setSound(null, null)
                        enableVibration(false)
                    },
                )
                nm.notify(
                    FORWARD_NOTIFICATION_ID,
                    Notification.Builder(appCtx, FORWARD_CHANNEL_ID)
                        .setSmallIcon(R.drawable.ic_stat_muse)
                        .setContentTitle(if (sent) "验证码已转发给 Muse" else "验证码已记入信箱待发")
                        .setContentText("来源：$app · 点开查看信箱")
                        .setContentIntent(openAppIntent(appCtx))
                        .setAutoCancel(true)
                        .setOnlyAlertOnce(true)
                        .setTimeoutAfter(15_000L)
                        .build(),
                )
            } catch (_: Exception) { /* best effort */ }
        }
    }

    private fun currentMode(ctx: Context): StatusNotificationState.Mode =
        StatusNotificationState.mode(
            connected = MobileAccessibilityService.instance?.hub?.connected ?: false,
            takeover = Prefs.takeover(ctx),
            controlling = controlling,
        )

    private fun post(ctx: Context) {
        if (!permitted(ctx)) return
        try {
            ensureChannel(ctx)
            val mode = currentMode(ctx)
            val nm = ctx.getSystemService(NotificationManager::class.java)
            // Migration: the pre-0.6.9 takeover entry was a second notification.
            nm.cancel(LEGACY_TAKEOVER_NOTIFICATION_ID)
            if (mode == StatusNotificationState.Mode.CONTROLLING) registerScene(ctx)
            nm.notify(NOTIFICATION_ID, build(ctx, mode))
            capsuleActive = mode == StatusNotificationState.Mode.CONTROLLING
            lastPostedAt = System.currentTimeMillis()
            pendingIntent = null
        } catch (e: Exception) {
            // Best effort only; never let the status entry break control actions.
        }
    }

    private fun build(ctx: Context, mode: StatusNotificationState.Mode): Notification {
        val openApp = openAppIntent(ctx)
        val builder = Notification.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_muse)
            .setContentTitle(StatusNotificationState.title(mode, lastIntent))
            .setContentText(StatusNotificationState.text(mode))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                action(
                    ctx,
                    StatusNotificationState.actionLabel(mode),
                    if (mode == StatusNotificationState.Mode.TAKEOVER) {
                        TakeoverController.ACTION_HANDBACK
                    } else {
                        TakeoverController.ACTION_TAKEOVER
                    },
                    if (mode == StatusNotificationState.Mode.TAKEOVER) 2 else 1,
                ),
            )
        if (mode == StatusNotificationState.Mode.CONTROLLING) {
            builder.setLargeIcon(Icon.createWithResource(ctx, R.drawable.ic_stat_muse))
            // Protocol has only show (0) and unmount (2); updates re-post 0.
            builder.addExtras(islandExtras(ctx))
        } else if (capsuleActive) {
            // Graceful unmount write; the shade entry itself stays.
            builder.addExtras(Bundle().apply { putInt("notification.superx.operation", 2) })
        }
        return builder.build()
    }

    /**
     * Full vivo OriginIsland extras for the controlling state. One shared
     * [Icon] instance goes into every bundle, as upstream sends it — a
     * per-bundle mismatch is how an island ends up with a blank side.
     * Title is the short brand ("Muse", also the capsule/left text);
     * content is the current intent (right capsule text).
     */
    private fun islandExtras(ctx: Context): Bundle {
        val icon = Icon.createWithResource(ctx, R.drawable.ic_stat_muse)
        val title = "Muse"
        val content = lastIntent
        val subText = "Muse 正在操作"
        val accent = 0xFFFF7A45.toInt()
        val baseInfos = Bundle().apply {
            putCharSequence("notification.superx.baseInfos.title", title)
            putCharSequence("notification.superx.baseInfos.content", content)
            putParcelable("notification.superx.baseInfos.icon", icon)
            putInt("notification.superx.baseInfos.subInfo", 1)
            putString("notification.superx.baseInfos.subText", subText)
        }
        // Capsule is required for the framework's template resolution.
        val capsule = Bundle().apply {
            putInt("notification.superx.capsule.state", 1)
            putCharSequence("notification.superx.capsule.content", title)
            putParcelable("notification.superx.capsule.icon", icon)
        }
        val infos = Bundle().apply {
            putString("notification.superx.infos.describe", subText)
            putString("notification.superx.infos.coreInfo", content)
            putParcelable("notification.superx.infos.image", icon)
        }
        val shortInfos = Bundle().apply {
            putString("notification.superx.shortInfos.describeShort", subText)
            putString("notification.superx.shortInfos.coreInfoShort", content)
            putParcelable("notification.superx.shortInfos.image", icon)
        }
        val leftInfo = Bundle().apply {
            putString("island.superx.leftInfo.content", title)
            putParcelable("island.superx.leftInfo.icon", icon)
        }
        // Right template 6: symmetric capsule on a colored background.
        val rightInfo = Bundle().apply {
            putString("island.superx.rightInfo.capsuleContent", content)
            putInt("island.superx.rightInfo.capsuleBgColor", accent)
        }
        val island = Bundle().apply {
            putInt("island.superx.leftTemplate", 1)
            putInt("island.superx.rightTemplate", 6)
            putBundle("island.superx.leftInfo", leftInfo)
            putBundle("island.superx.rightInfo", rightInfo)
        }
        return Bundle().apply {
            putInt("notification.superx.operation", 0)
            putBoolean("notification.superx.showNotify", true)
            putInt("notification.superx.template", 1)
            putString("notification.superx.scene", ISLAND_SCENE)
            putInt("notification.superx.changedRecord", 0)
            putBundle("notification.superx.baseInfos", baseInfos)
            putBundle("notification.superx.capsule", capsule)
            putBundle("notification.superx.infos", infos)
            putBundle("notification.superx.shortInfos", shortInfos)
            putBundle("notification.superx.island", island)
        }
    }

    /**
     * vivo's own apps register their scene through the hidden
     * NotificationManager.setSuperXInfosSceneList before their first
     * island; upstream does the same. Reflective and fully guarded: on
     * ROMs without the method (or where a non-whitelisted package is
     * refused) this is a silent no-op and the extras alone carry the
     * payload. No package-name spoofing.
     */
    private fun registerScene(ctx: Context) {
        try {
            val method = NotificationManager::class.java.getMethod(
                "setSuperXInfosSceneList",
                MutableList::class.java,
                MutableList::class.java,
                MutableList::class.java,
                MutableList::class.java,
            )
            method.invoke(
                ctx.getSystemService(Context.NOTIFICATION_SERVICE),
                arrayListOf(ISLAND_SCENE),
                arrayListOf("true"),
                arrayListOf(ctx.packageName),
                arrayListOf("true"),
            )
        } catch (_: Exception) {
            // Method absent or refused: best effort only.
        }
    }

    private fun action(ctx: Context, label: String, action: String, requestCode: Int): Notification.Action {
        val pi = PendingIntent.getBroadcast(
            ctx, requestCode,
            Intent(action).setPackage(ctx.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(
            Icon.createWithResource(ctx, R.drawable.ic_stat_muse), label, pi,
        ).build()
    }

    private fun openAppIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // Same channel id as before (importance cannot be raised after
        // creation); re-creating updates the visible name/description.
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Muse 连接状态", NotificationManager.IMPORTANCE_LOW).apply {
                description = "常驻显示 Muse 的连接状态（待命/操作中/已接管），可点按钮接管或交还"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private fun permitted(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private const val CHANNEL_ID = "control_intent_v2"
    private const val NOTIFICATION_ID = 0x4D43 // "MC"
    private const val LEGACY_TAKEOVER_NOTIFICATION_ID = 0x4D44 // "MD"
    private const val FORWARD_CHANNEL_ID = "otp_forward_notice"
    private const val FORWARD_NOTIFICATION_ID = 0x4D46 // "MF"
    private const val ISLAND_SCENE = "TRAIN"
    private const val THROTTLE_MS = 500L
}

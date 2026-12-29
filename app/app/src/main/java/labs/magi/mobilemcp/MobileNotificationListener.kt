package labs.magi.mobilemcp

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Second service: reads the notification shade (incl. OTP codes, which the
 * owner explicitly allowed) and triggers actions/replies. Enabled by the
 * user in Settings → 通知使用权（读通知/验证码）.
 *
 * Known failure mode: after an overlay update or toggling the setting, the
 * system may leave the grant in place without binding the service
 * (onListenerConnected never fires, instance stays null). [ensureBound]
 * detects granted-but-unbound and asks the system to rebind.
 */
class MobileNotificationListener : NotificationListenerService() {
    enum class AccessState { NOT_GRANTED, GRANTED_UNBOUND, CONNECTED }

    companion object {
        private const val DEDUP_WINDOW_MS = 5 * 60 * 1000L
        @Volatile var instance: MobileNotificationListener? = null
            private set
        fun require(ctx: Context? = null): MobileNotificationListener {
            instance?.let { return it }
            if (ctx != null) ensureBound(ctx)
            fail(
                "NO_NOTIFICATION_ACCESS",
                if (ctx != null && granted(ctx))
                    "通知使用权已授予但监听服务未连接，已请求系统重绑；稍等几秒重试，或在 MobileMCP 里点「通知使用权（读通知/验证码）」修复。"
                else
                    "通知使用权（读通知/验证码）未授予。在 MobileMCP 里点「通知使用权（读通知/验证码）」，在系统设置里开启 MobileMCP。",
            )
        }

        /** True when Settings.Secure lists this app's listener as enabled. */
        fun granted(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(
                ctx.contentResolver, "enabled_notification_listeners",
            ) ?: return false
            return flat.split(':').any { entry ->
                ComponentName.unflattenFromString(entry)?.packageName == ctx.packageName
            }
        }

        fun state(ctx: Context): AccessState = when {
            instance != null -> AccessState.CONNECTED
            granted(ctx) -> AccessState.GRANTED_UNBOUND
            else -> AccessState.NOT_GRANTED
        }

        /** If granted but unbound, ask the system to (re)bind the listener. Returns true if a rebind was requested. */
        fun ensureBound(ctx: Context): Boolean {
            if (instance != null || !granted(ctx)) return false
            return try {
                requestRebind(ComponentName(ctx, MobileNotificationListener::class.java))
                Status.log("通知监听已授予未连接，已请求重绑")
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    // Dedup for OTP forwarding: notification key and (package+code), 5-minute window.
    private val forwardedKeys = HashMap<String, Long>()
    private val forwardedCodes = HashMap<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try { maybeYieldIsland(sbn) } catch (_: Exception) { /* never break the listener */ }
        try { maybeForwardOtp(sbn) } catch (_: Exception) { /* never break the listener */ }
    }

    /**
     * The real atomic island shows verification codes / calls where our fake
     * pill sits; yield immediately so the owner can read his own code. Runs
     * regardless of forwarding switches and dedup — every code arrival
     * re-yields. Detection only; the code itself is never logged here.
     */
    private fun maybeYieldIsland(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        val e = n.extras
        val text = listOf(
            e.getCharSequence(Notification.EXTRA_TITLE),
            e.getCharSequence(Notification.EXTRA_BIG_TEXT),
            e.getCharSequence(Notification.EXTRA_TEXT),
            e.getCharSequence(Notification.EXTRA_SUB_TEXT),
        ).joinToString("\n") { it?.toString() ?: "" }
        val hasOtp = OtpExtract.extract(text) != null
        if (IslandYield.shouldYield(n.category, n.fullScreenIntent != null, hasOtp)) {
            MobileAccessibilityService.instance?.indicator?.yieldToSystemIsland()
        }
    }

    /**
     * Owner-requested forwarding: a notification carrying a verification
     * code is reported to the agent over the hub (event otp_notification) and
     * recorded in the local mailbox. Requires both 允许读取验证码 and
     * 验证码通知转发 switches. Own notifications, group summaries and
     * ongoing entries never forward; non-OTP notifications never forward.
     */
    private fun maybeForwardOtp(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.isOngoing) return
        if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (!Prefs.otpAllowed(this) || !Prefs.otpForward(this)) return
        val e = sbn.notification.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        val lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.joinToString("\n") { it.toString() } ?: ""
        val sub = e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: ""
        val code = OtpExtract.extract("$title\n$text\n$lines\n$sub") ?: return
        val now = System.currentTimeMillis()
        forwardedKeys.entries.removeAll { now - it.value > DEDUP_WINDOW_MS }
        forwardedCodes.entries.removeAll { now - it.value > DEDUP_WINDOW_MS }
        val codeKey = "${sbn.packageName}:$code"
        if (forwardedKeys.containsKey(sbn.key) || forwardedCodes.containsKey(codeKey)) return
        forwardedKeys[sbn.key] = now
        forwardedCodes[codeKey] = now
        val app = try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(sbn.packageName, 0),
            ).toString()
        } catch (_: Exception) { sbn.packageName }
        val summary = listOf(text, lines).firstOrNull { it.isNotBlank() } ?: title
        val id = ForwardMailbox.add(this, app, sbn.packageName, title, summary, code, sbn.postTime)
        val sent = MobileAccessibilityService.instance?.hub
            ?.sendOtpEvent(app, title, code, sbn.postTime) ?: false
        if (sent) ForwardMailbox.setStatus(this, id, "sent")
        Status.log("验证码通知已${if (sent) "转发给智能体" else "记入信箱待发"}（$app）")
        // No top capsule here: it would cover the real island showing the
        // code to the owner. Plain shade notification instead (owner asked
        // to keep the 已转发提示, just not on the island).
        StatusNotification.showForwarded(this, app, sent)
    }

    override fun onListenerConnected() { instance = this; Status.log("通知监听已连接") }
    override fun onListenerDisconnected() {
        instance = null
        Status.log("通知监听已断开")
        // System dropped the binding (update/ROM quirk): ask to come back.
        try { requestRebind(ComponentName(this, MobileNotificationListener::class.java)) } catch (_: Exception) {}
    }

    private fun find(key: String): StatusBarNotification = activeNotifications.firstOrNull { it.key == key } ?: fail("NOTIFICATION_GONE", "No active notification with key $key; call get_notifications again.")

    fun list(pkg: String, query: String, limit: Int, includeOngoing: Boolean): JSONObject {
        val pm = packageManager
        val all = (activeNotifications ?: emptyArray()).filter { sbn ->
            (pkg.isEmpty() || sbn.packageName == pkg) && (includeOngoing || !sbn.isOngoing) && (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
        }.sortedByDescending { it.postTime }
        val q = query.lowercase()
        val arr = JSONArray()
        for (sbn in all) {
            val n = sbn.notification; val e = n.extras
            val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
            val lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n") { it.toString() } ?: ""
            val sub = e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: ""
            if (q.isNotEmpty() && !"$title $text $lines $sub".lowercase().contains(q)) continue
            val label = try { pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString() } catch (_: Exception) { sbn.packageName }
            val actions = JSONArray()
            n.actions?.forEachIndexed { i, a -> actions.put(JSONObject().put("index", i).put("title", a.title?.toString() ?: "").put("reply", a.remoteInputs?.isNotEmpty() == true)) }
            val o = JSONObject().put("key", sbn.key).put("package", sbn.packageName).put("app", label).put("time", sbn.postTime).put("title", title).put("text", text.take(2000))
            if (lines.isNotEmpty()) o.put("lines", lines.take(2000)); if (sub.isNotEmpty()) o.put("subText", sub)
            if (sbn.isOngoing) o.put("ongoing", true); if (n.category != null) o.put("category", n.category)
            if (actions.length() > 0) o.put("actions", actions)
            arr.put(o); if (arr.length() >= limit) break
        }
        return JSONObject().put("notifications", arr).put("total", all.size)
    }

    fun open(key: String): JSONObject {
        val sbn = find(key)
        val pi = sbn.notification.contentIntent ?: fail("NO_CONTENT_INTENT", "This notification has nothing to open.")
        pi.send()
        return JSONObject().put("ok", true).put("package", sbn.packageName)
    }

    fun act(key: String, which: Any, text: String?): JSONObject {
        val sbn = find(key); val actions = sbn.notification.actions ?: fail("NO_ACTIONS", "This notification has no actions.")
        val action = when (which) {
            is Int -> actions.getOrNull(which)
            else -> actions.firstOrNull { it.title?.toString().equals(which.toString(), true) } ?: actions.firstOrNull { it.title?.toString()?.contains(which.toString(), true) == true }
        } ?: fail("NO_SUCH_ACTION", "Actions: ${actions.mapIndexed { i, a -> "$i:${a.title}" }}")
        val inputs = action.remoteInputs
        if (!inputs.isNullOrEmpty()) {
            if (text.isNullOrEmpty()) fail("REPLY_TEXT_REQUIRED", "Action '${action.title}' expects text.")
            val intent = Intent(); val results = Bundle()
            for (ri in inputs) results.putCharSequence(ri.resultKey, text)
            RemoteInput.addResultsToIntent(inputs, intent, results)
            action.actionIntent.send(this, 0, intent)
            return JSONObject().put("ok", true).put("action", action.title?.toString()).put("replied", true)
        }
        action.actionIntent.send()
        return JSONObject().put("ok", true).put("action", action.title?.toString())
    }

    fun dismiss(key: String?, all: Boolean): JSONObject {
        if (all) { cancelAllNotifications(); return JSONObject().put("ok", true).put("all", true) }
        find(key ?: fail("BAD_ARGS", "key or all:true required")); cancelNotification(key)
        return JSONObject().put("ok", true).put("key", key)
    }
}

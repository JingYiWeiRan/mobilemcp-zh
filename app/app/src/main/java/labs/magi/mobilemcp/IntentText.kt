package labs.magi.mobilemcp

import org.json.JSONObject

/**
 * Short Chinese description of what the agent is doing right now, shown in the
 * control capsule (and the atomic-island notification) instead of a fixed
 * "正在控制手机" label. An explicit `intent` param from the caller wins;
 * otherwise the text is derived from the action and its params. Typed text,
 * clipboard content and shell commands are never shown, so passwords and
 * verification codes cannot leak onto the screen.
 */
object IntentText {
    const val MAX_CHARS = 18

    fun describe(action: String, params: JSONObject): String {
        explicit(params)?.let { return it }
        return truncate(
            when (action) {
                "apps.open" -> "打开${params.optString("app").ifBlank { "应用" }}"
                "apps.openUrl" -> "打开链接"
                "apps.list" -> "查看应用列表"
                "apps.uninstall" -> "卸载应用"
                "interact.tap" -> tapText(params)
                "interact.type" -> params.optString("field").takeIf { it.isNotBlank() }
                    ?.let { "在「$it」输入文字" } ?: "输入文字"
                "interact.swipe", "interact.scroll" -> "滑动页面"
                "interact.scrollUntil" -> params.optString("text").takeIf { it.isNotBlank() }
                    ?.let { "查找「$it」" } ?: "滑动查找"
                "interact.drag" -> "拖动"
                "interact.pinch" -> "缩放页面"
                "interact.gesture" -> "执行手势"
                "interact.setClipboard" -> "复制文字"
                "interact.key" -> keyText(params.optString("key"))
                "screen.snapshot", "screen.screenshot" -> "查看屏幕"
                "screen.readText" -> "读取屏幕文字"
                "screen.waitFor" -> "等待页面"
                // Reads show the act only, never notification/OTP content.
                "notifications.list" -> if (params.optBoolean("otp", false)) "读取验证码" else "读取通知"
                "notifications.open" -> "打开通知"
                "notifications.act" -> "处理通知"
                "notifications.dismiss" -> "清除通知"
                "mailbox.list" -> "查看转发信箱"
                "system.openSettings" -> "打开设置"
                "system.startIntent" -> "打开页面"
                "system.media" -> "媒体控制"
                "system.volume" -> "调整音量"
                "system.brightness" -> "调整亮度"
                "system.rotation" -> "旋转屏幕"
                "system.dnd" -> "勿扰模式"
                "system.flashlight" -> if (params.optBoolean("on", true)) "打开手电筒" else "关闭手电筒"
                "system.wake" -> "点亮屏幕"
                "shell.run" -> "执行命令"
                "device.batch" -> "执行一组操作"
                else -> "操作手机"
            },
        )
    }

    /** Intent for one step inside a device.batch, whose kinds use short names. */
    fun describeStep(kind: String, step: JSONObject): String {
        explicit(step)?.let { return it }
        val action = when (kind) {
            "tap" -> "interact.tap"
            "type" -> "interact.type"
            "scroll" -> "interact.scroll"
            "swipe" -> "interact.swipe"
            "drag" -> "interact.drag"
            "pinch" -> "interact.pinch"
            "gesture" -> "interact.gesture"
            "scrollUntil" -> "interact.scrollUntil"
            "openSettings" -> "system.openSettings"
            "readText" -> "screen.readText"
            "key" -> "interact.key"
            "openApp" -> "apps.open"
            "openUrl" -> "apps.openUrl"
            "waitFor" -> "screen.waitFor"
            "snapshot" -> "screen.snapshot"
            else -> return truncate("操作手机")
        }
        return describe(action, step)
    }

    private fun explicit(params: JSONObject): String? =
        params.optString("intent").trim().takeIf { it.isNotEmpty() }?.let { truncate(it) }

    private fun tapText(params: JSONObject): String {
        val verb = when {
            params.optBoolean("longPress") -> "长按"
            params.optBoolean("doubleTap") -> "双击"
            else -> "点击"
        }
        val text = params.optString("text").trim()
        return if (text.isNotEmpty()) "$verb「$text」" else "${verb}屏幕"
    }

    private fun keyText(key: String): String = when (key) {
        "back" -> "返回"
        "home" -> "回到桌面"
        "recents" -> "最近任务"
        "notifications" -> "打开通知栏"
        "quick_settings" -> "快捷设置"
        "power" -> "电源菜单"
        "lock" -> "锁屏"
        "enter" -> "确认"
        "dismiss_notifications" -> "关闭通知栏"
        else -> "按键操作"
    }

    fun truncate(text: String): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= MAX_CHARS) clean else clean.take(MAX_CHARS - 1) + "…"
    }
}

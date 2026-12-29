package labs.magi.mobilemcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentTextTest {
    @Test fun explicitIntentWins() {
        val params = JSONObject().put("app", "支付宝").put("intent", "打开支付宝查积分")
        assertEquals("打开支付宝查积分", IntentText.describe("apps.open", params))
    }

    @Test fun derivedIntents() {
        assertEquals("打开支付宝", IntentText.describe("apps.open", JSONObject().put("app", "支付宝")))
        assertEquals("点击「我的」", IntentText.describe("interact.tap", JSONObject().put("text", "我的")))
        assertEquals("点击屏幕", IntentText.describe("interact.tap", JSONObject().put("x", 10).put("y", 20)))
        assertEquals("长按「图标」", IntentText.describe("interact.tap", JSONObject().put("text", "图标").put("longPress", true)))
        assertEquals("滑动页面", IntentText.describe("interact.swipe", JSONObject()))
        assertEquals("查看屏幕", IntentText.describe("screen.snapshot", JSONObject()))
        assertEquals("返回", IntentText.describe("interact.key", JSONObject().put("key", "back")))
        assertEquals("回到桌面", IntentText.describe("interact.key", JSONObject().put("key", "home")))
        assertEquals("打开通知", IntentText.describe("notifications.open", JSONObject()))
        assertEquals("读取通知", IntentText.describe("notifications.list", JSONObject()))
        assertEquals("读取验证码", IntentText.describe("notifications.list", JSONObject().put("otp", true)))
        assertEquals("查看屏幕", IntentText.describe("screen.screenshot", JSONObject()))
        assertEquals("读取屏幕文字", IntentText.describe("screen.readText", JSONObject()))
    }

    @Test fun typedContentNeverShown() {
        val secret = "123456"
        val text = IntentText.describe("interact.type", JSONObject().put("text", secret))
        assertEquals("输入文字", text)
        assertFalse(text.contains(secret))
        val clip = IntentText.describe("interact.setClipboard", JSONObject().put("text", secret))
        assertFalse(clip.contains(secret))
        val shell = IntentText.describe("shell.run", JSONObject().put("command", "echo $secret"))
        assertFalse(shell.contains(secret))
    }

    @Test fun truncatesToLimit() {
        val long = "打开一个名字非常非常长的应用去完成一件事情"
        val text = IntentText.describe("apps.open", JSONObject().put("intent", long))
        assertTrue(text.length <= IntentText.MAX_CHARS)
        assertTrue(text.endsWith("…"))
    }

    @Test fun batchSteps() {
        assertEquals("打开微信", IntentText.describeStep("openApp", JSONObject().put("app", "微信")))
        assertEquals("点击「发送」", IntentText.describeStep("tap", JSONObject().put("text", "发送")))
        assertEquals("查余额", IntentText.describeStep("tap", JSONObject().put("intent", "查余额")))
    }
}

package labs.magi.mobilemcp

import org.junit.Assert.*
import org.junit.Test

class ControlActionsTest {
    @Test fun operatingActionsShowIndicator() {
        for (action in listOf(
            "screen.snapshot", "screen.screenshot", "screen.waitFor", "screen.readText",
            "interact.tap", "interact.type", "interact.swipe", "interact.key", "interact.setClipboard",
            "apps.open", "apps.openUrl", "apps.uninstall", "apps.list",
            "system.openSettings", "system.startIntent", "system.wake", "system.flashlight",
            "notifications.list", "notifications.open", "notifications.act", "notifications.dismiss",
            "device.batch", "shell.run",
        )) {
            assertTrue(action, ControlActions.isControlAction(action))
        }
    }

    @Test fun statusQueriesStaySilent() {
        for (action in listOf(
            "device.status", "device.info", "device.executionPolicy",
            "shell.status", "future.unknown",
        )) {
            assertFalse(action, ControlActions.isControlAction(action))
        }
    }

    @Test fun readsPromptButOtpPermissionCheckStaysSilent() {
        // Owner asked for reads to prompt too; only the permission status
        // check (like device.status/info) stays silent.
        assertTrue(ControlActions.isControlAction("notifications.list", org.json.JSONObject()))
        assertTrue(ControlActions.isControlAction("notifications.list", org.json.JSONObject().put("otp", true)))
        assertFalse(ControlActions.isControlAction("notifications.list", org.json.JSONObject().put("otpPermission", true)))
        assertTrue(ControlActions.isControlAction("screen.snapshot", org.json.JSONObject()))
        assertTrue(ControlActions.isControlAction("screen.screenshot", org.json.JSONObject()))
        assertFalse(ControlActions.isControlAction("device.status", org.json.JSONObject()))
        assertFalse(ControlActions.isControlAction("device.info", org.json.JSONObject()))
    }
}

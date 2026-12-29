package labs.magi.mobilemcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeoverTest {
    @Test fun statusQueriesStayAllowedDuringTakeover() {
        for (a in listOf("device.status", "device.info", "device.executionPolicy", "shell.status"))
            assertTrue(a, a in Dispatcher.TAKEOVER_ALLOWED)
    }

    @Test fun toggleFlipsTakeoverState() {
        assertTrue(TakeoverState.toggled(false))
        assertFalse(TakeoverState.toggled(true))
        // Tile tap / notification action / capsule tap all route through toggle/set.
        var state = false
        state = TakeoverState.toggled(state); assertTrue(state)
        state = TakeoverState.toggled(state); assertFalse(state)
    }

    @Test fun labelsReflectTakeoverState() {
        assertEquals("已接管 · Muse 停手", TakeoverState.tileSubtitle(true))
        assertEquals("Muse 可控制", TakeoverState.tileSubtitle(false))
        assertEquals("你已接管", TakeoverState.capsuleText(true, "打开支付宝"))
        assertEquals("接管", TakeoverState.buttonText(false))
        assertEquals("交还", TakeoverState.buttonText(true))
        assertEquals("打开支付宝", TakeoverState.capsuleText(false, "打开支付宝"))
    }

    @Test fun controlActionsAreRejectedDuringTakeover() {
        for (a in listOf(
            "screen.snapshot", "screen.screenshot", "interact.tap", "interact.type",
            "apps.open", "system.wake", "notifications.open", "notifications.list",
            "device.batch", "shell.run",
        )) assertFalse(a, a in Dispatcher.TAKEOVER_ALLOWED)
    }
}

class StatusNotificationStateTest {
    @Test fun modeReflectsConnectionTakeoverAndControl() {
        assertEquals(StatusNotificationState.Mode.DISCONNECTED,
            StatusNotificationState.mode(connected = false, takeover = false, controlling = false))
        assertEquals(StatusNotificationState.Mode.IDLE,
            StatusNotificationState.mode(connected = true, takeover = false, controlling = false))
        assertEquals(StatusNotificationState.Mode.CONTROLLING,
            StatusNotificationState.mode(connected = true, takeover = false, controlling = true))
        // Takeover wins over everything, even a dropped connection.
        assertEquals(StatusNotificationState.Mode.TAKEOVER,
            StatusNotificationState.mode(connected = false, takeover = true, controlling = false))
        assertEquals(StatusNotificationState.Mode.TAKEOVER,
            StatusNotificationState.mode(connected = true, takeover = true, controlling = true))
    }

    @Test fun titlesAndActionsReflectMode() {
        assertEquals("Muse 未连接", StatusNotificationState.title(StatusNotificationState.Mode.DISCONNECTED, ""))
        assertEquals("Muse 已连接 · 待命", StatusNotificationState.title(StatusNotificationState.Mode.IDLE, ""))
        assertEquals("打开支付宝", StatusNotificationState.title(StatusNotificationState.Mode.CONTROLLING, "打开支付宝"))
        assertEquals("你已接管，Muse 已停手", StatusNotificationState.title(StatusNotificationState.Mode.TAKEOVER, "打开支付宝"))
        assertEquals("接管（让 Muse 停手）", StatusNotificationState.actionLabel(StatusNotificationState.Mode.IDLE))
        assertEquals("接管（让 Muse 停手）", StatusNotificationState.actionLabel(StatusNotificationState.Mode.CONTROLLING))
        assertEquals("交还控制", StatusNotificationState.actionLabel(StatusNotificationState.Mode.TAKEOVER))
    }
}

package labs.magi.mobilemcp

import org.junit.Assert.*
import org.junit.Test

class ExecutionPolicyTest {
    @Test fun backgroundModeRejectsScreenAndPendingIntentEscapeRoutes() {
        for (action in listOf("apps.open", "notifications.open", "notifications.act", "device.batch", "screen.snapshot", "screen.screenshot", "interact.tap", "system.startIntent", "system.wake", "future.unknown")) {
            assertFalse(action, ExecutionPolicy.allowed(action, true))
        }
    }
    @Test fun screenModePreservesExistingActions() {
        assertTrue(ExecutionPolicy.allowed("apps.open", false))
        assertTrue(ExecutionPolicy.allowed("device.batch", false))
    }
    @Test fun independentReadQueueContainsNoScreenReadsOrMutations() {
        assertEquals(setOf("shell.status", "device.status", "device.executionPolicy", "apps.list", "notifications.list", "mailbox.list"), ExecutionPolicy.readActions)
        assertFalse(ExecutionPolicy.readActions.contains("shell.run"))
        assertTrue(ExecutionPolicy.allowed("shell.run", true))
        assertTrue(ExecutionPolicy.backgroundActions.containsAll(ExecutionPolicy.readActions))
    }
    @Test fun backgroundReadsDoNotHoldTheCpuAwake() {
        for (action in ExecutionPolicy.readActions) assertFalse(action, ExecutionPolicy.needsCpuAwake(action, false))
        assertFalse(ExecutionPolicy.needsCpuAwake("device.info", true))
        assertTrue(ExecutionPolicy.needsCpuAwake("device.info", false))
        assertTrue(ExecutionPolicy.needsCpuAwake("screen.snapshot", true))
    }
}

package labs.magi.mobilemcp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlGateTest {
    @Test fun allowModeNeverAsks() {
        ControlGate.endSession()
        assertFalse(ControlGate.needsApproval(askMode = false, nowMs = 1_000))
    }

    @Test fun askModeAsksFirstThenSessionAutoAllows() {
        ControlGate.endSession()
        assertTrue(ControlGate.needsApproval(askMode = true, nowMs = 1_000))
        ControlGate.approve(1_000)
        assertFalse(ControlGate.needsApproval(askMode = true, nowMs = 2_000))
    }

    @Test fun idleTimeoutClosesSessionAndAsksAgain() {
        ControlGate.approve(0)
        assertFalse(ControlGate.needsApproval(true, ControlGate.IDLE_MS - 1))
        assertTrue(ControlGate.needsApproval(true, ControlGate.IDLE_MS))
    }

    @Test fun touchExtendsSession() {
        ControlGate.approve(0)
        ControlGate.touch(ControlGate.IDLE_MS - 1_000)
        assertFalse(ControlGate.needsApproval(true, ControlGate.IDLE_MS + 1_000))
        assertTrue(ControlGate.needsApproval(true, ControlGate.IDLE_MS * 2))
    }

    @Test fun endSessionAsksAgain() {
        ControlGate.approve(0)
        ControlGate.endSession()
        assertTrue(ControlGate.needsApproval(true, 1_000))
    }

    @Test fun mailboxAndNotificationReadsAreNotGated() {
        assertFalse(ControlGate.isGated("mailbox.list"))
        assertFalse(ControlGate.isGated("notifications.list"))
        assertFalse(ControlGate.isGated("device.status"))
        assertTrue(ControlGate.isGated("interact.tap"))
        assertTrue(ControlGate.isGated("screen.screenshot"))
        assertTrue(ControlGate.isGated("device.batch"))
        assertTrue(ControlGate.isGated("shell.run"))
    }
}

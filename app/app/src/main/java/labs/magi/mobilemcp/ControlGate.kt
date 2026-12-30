package labs.magi.mobilemcp

/**
 * Ask-before-control session gate (owner-requested).
 *
 * In 询问 mode the first control action of a session asks the owner in the
 * island; approval opens a session where further actions run automatically.
 * The session closes after [IDLE_MS] without a control action (the agent
 * has stopped controlling), on takeover, or when the mode changes — the
 * next control action then asks again. Pure time-based logic so it can be
 * unit-tested without Android.
 */
object ControlGate {
    const val IDLE_MS = 180_000L

    @Volatile private var approvedUntilMs = 0L

    /** Actions that need approval in 询问 mode. Mailbox/notification reads
     * stay ungated so the OTP subscription flow keeps working. */
    fun isGated(action: String): Boolean =
        action == "shell.run" || action == "device.batch" ||
            action == "notifications.open" || action == "notifications.act" ||
            action == "notifications.dismiss" ||
            listOf("screen.", "interact.", "apps.", "system.").any { action.startsWith(it) }

    fun needsApproval(askMode: Boolean, nowMs: Long): Boolean =
        askMode && nowMs >= approvedUntilMs

    fun approve(nowMs: Long) {
        approvedUntilMs = nowMs + IDLE_MS
    }

    /** Each control action keeps the approved session alive. */
    fun touch(nowMs: Long) {
        if (nowMs < approvedUntilMs) approvedUntilMs = nowMs + IDLE_MS
    }

    fun endSession() {
        approvedUntilMs = 0L
    }

    fun sessionActive(nowMs: Long): Boolean = nowMs < approvedUntilMs
}

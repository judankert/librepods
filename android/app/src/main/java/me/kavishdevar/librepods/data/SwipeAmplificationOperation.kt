package me.kavishdevar.librepods.data

/** Screen-only request overlay; never writes optimistic values into the shared peer cache. */
data class SwipeAmplificationOperationState(
    val version: Long = 0,
    val requestedTarget: Boolean? = null,
    val pending: Boolean = false,
    val outcome: HearingAidOutcome = HearingAidOutcome.IDLE,
    val message: String? = null
)

class SwipeAmplificationOperation {
    private var state = SwipeAmplificationOperationState()
    private var started = false
    private var sent = false
    private var reply: Boolean? = null
    private var replyFresh = false
    private var previousTarget: Boolean? = null

    @Synchronized fun snapshot(): SwipeAmplificationOperationState = state
    @Synchronized fun request(target: Boolean, connected: Boolean): Long? {
        if (!connected || state.pending) return null
        previousTarget = state.requestedTarget
        started = false; sent = false; reply = null; replyFresh = false
        state = SwipeAmplificationOperationState(state.version + 1, target, true,
            HearingAidOutcome.SENDING, "Sending swipe amplification command.")
        return state.version
    }
    @Synchronized fun sendStarted(version: Long) {
        if (state.version == version && state.pending) started = true
    }
    @Synchronized fun sent(version: Long, success: Boolean) {
        if (state.version != version || !state.pending) return
        if (!success) {
            state = state.copy(requestedTarget = previousTarget, pending = false,
                outcome = HearingAidOutcome.SEND_FAILED, message = "Swipe amplification command could not be sent; retry.")
            started = false
            return
        }
        sent = true
        state = state.copy(outcome = HearingAidOutcome.SENT, message = "Command sent; waiting for a status reply.")
        reconcile()
    }
    @Synchronized fun observed(value: Boolean?, fresh: Boolean = true) {
        if (!fresh || !started || value == null) return
        reply = value; replyFresh = true
        reconcile()
    }
    private fun reconcile() {
        // During a newer pending request, an old conflicting reply cannot erase its intent.
        if (sent && replyFresh && (reply == state.requestedTarget || !state.pending)) {
            state = state.copy(requestedTarget = null, pending = false,
                outcome = HearingAidOutcome.CONFIRMED, message = "Swipe amplification status received from AirPods.")
            started = false
        }
    }
    @Synchronized fun expire(version: Long): Boolean {
        if (state.version != version || !state.pending || !sent) return false
        state = state.copy(pending = false, outcome = HearingAidOutcome.TELEMETRY_UNAVAILABLE,
            message = "Command sent; no status reply received.")
        // Do not reconcile an old conflicting reply on timeout; wait for a new peer arrival.
        replyFresh = false
        return true
    }
    @Synchronized fun reset() {
        state = SwipeAmplificationOperationState(version = state.version + 1)
        started = false; sent = false; replyFresh = false; reply = null; previousTarget = null
    }
}

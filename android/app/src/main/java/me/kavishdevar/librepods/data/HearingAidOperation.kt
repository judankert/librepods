package me.kavishdevar.librepods.data

/** Local transport success is not peer confirmation (and ATT settings are not enable telemetry). */
enum class HearingAidOutcome { IDLE, SENDING, SENT, CONFIRMED, TELEMETRY_UNAVAILABLE, PARTIAL_SEND_FAILED, SEND_FAILED }

data class HearingAidOperationState(
    val version: Long = 0,
    val requestedTarget: Boolean? = null,
    val pending: Boolean = false,
    val outcome: HearingAidOutcome = HearingAidOutcome.IDLE,
    val message: String? = null
)

/**
 * Each field becomes eligible before its own IO, so immediate replies between writes are retained.
 * No transaction IDs exist: an identical delayed reply after a new send-start is indistinguishable
 * from that send's reply. Versions reject stale local completions, not this protocol ambiguity.
 */
class HearingAidOperation {
    private var state = HearingAidOperationState()
    private var aidStarted = false
    private var assistStarted = false
    private var aidFresh = false
    private var assistFresh = false
    private var aid: Boolean? = null
    private var assist: Boolean? = null
    private var allSent = false

    @Synchronized fun snapshot(): HearingAidOperationState = state
    @Synchronized fun request(target: Boolean, connected: Boolean): Long? {
        if (!connected || state.pending) return null
        clearObservations()
        state = HearingAidOperationState(state.version + 1, target, true,
            HearingAidOutcome.SENDING, "Sending Hearing Aid ${if (target) "ON" else "OFF"} command.")
        return state.version
    }
    @Synchronized fun sendStarted(version: Long, isAid: Boolean) {
        if (state.version != version || !state.pending) return
        if (isAid) { aidStarted = true; aidFresh = false }
        else { assistStarted = true; assistFresh = false }
    }
    @Synchronized fun sent(version: Long, aidSent: Boolean, assistSent: Boolean) {
        if (state.version != version || !state.pending) return
        if (!aidSent || !assistSent) {
            allSent = false
            state = state.copy(pending = false,
                // A partial pair can leave the peer mixed; preserve intent but never call it confirmed.
                requestedTarget = if (aidSent || assistSent) state.requestedTarget else null,
                outcome = if (aidSent || assistSent) HearingAidOutcome.PARTIAL_SEND_FAILED else HearingAidOutcome.SEND_FAILED,
                message = if (aidSent || assistSent) "Only part of the Hearing Aid command was sent; retry." else "Hearing Aid command could not be sent; retry.")
            return
        }
        allSent = true
        state = state.copy(outcome = HearingAidOutcome.SENT, message = "Command sent; waiting for a status reply.")
        settle()
    }
    /** Cached registration replay is never evidence of a response to this request. */
    @Synchronized fun observed(isAid: Boolean, value: Boolean?, fresh: Boolean = true) {
        if (!fresh || state.requestedTarget == null) return
        if (isAid && aidStarted) { aid = value; aidFresh = true }
        else if (!isAid && assistStarted) { assist = value; assistFresh = true }
        settle()
    }
    private fun settle() {
        if (allSent && aidFresh && assistFresh && aid != null && assist != null) {
            if (aid == state.requestedTarget && assist == state.requestedTarget) {
                state = state.copy(requestedTarget = null, pending = false,
                    outcome = HearingAidOutcome.CONFIRMED, message = "Confirmed by AirPods.")
                clearObservations()
            } else if (!state.pending) {
                // A fresh late pair is authoritative even when it contradicts the request.
                // Drop the local overlay, so the screen renders the actual peer controls.
                state = state.copy(requestedTarget = null, outcome = HearingAidOutcome.IDLE, message = null)
                clearObservations()
            }
        }
    }
    @Synchronized fun expire(version: Long): Boolean {
        if (state.version != version || !state.pending || !allSent) return false
        state = state.copy(pending = false, outcome = HearingAidOutcome.TELEMETRY_UNAVAILABLE,
            message = "Command sent; no status reply received.")
        // Keep observation eligibility: a genuine late matching pair clears this diagnostic.
        return true
    }
    private fun clearObservations() {
        aidStarted = false; assistStarted = false
        aidFresh = false; assistFresh = false
        aid = null; assist = null; allSent = false
    }
    @Synchronized fun reset() {
        state = HearingAidOperationState(version = state.version + 1)
        clearObservations()
    }
}

package me.kavishdevar.librepods.data

import org.junit.Assert.*
import org.junit.Test

class SwipeAmplificationOperationTest {
    private fun send(op: SwipeAmplificationOperation, target: Boolean): Long {
        val id = op.request(target, true)!!
        op.sendStarted(id)
        op.sent(id, true)
        return id
    }

    @Test fun silentPeerAllowsAlternatingOffOnInsteadOfRepeatedOff() {
        val op = SwipeAmplificationOperation()
        var peerValue = true
        val targets = mutableListOf<Boolean>()
        repeat(8) {
            val displayed = op.snapshot().requestedTarget ?: peerValue
            val target = !displayed
            targets.add(target)
            val id = send(op, target)
            assertEquals(target, op.snapshot().requestedTarget)
            assertTrue(op.expire(id))
        }
        assertEquals(listOf(false, true, false, true, false, true, false, true), targets)
        assertTrue(peerValue) // Requested UI state never mutates confirmed state.
    }

    @Test fun pendingBlocksDuplicateAndDisconnectedRequestIsRejected() {
        val op = SwipeAmplificationOperation()
        assertNull(op.request(true, false))
        send(op, false)
        assertNull(op.request(true, true))
    }

    @Test fun immediateFreshReplySettlesOnlyAfterSuccessfulSend() {
        val op = SwipeAmplificationOperation()
        val id = op.request(false, true)!!
        op.sendStarted(id)
        op.observed(false)
        assertTrue(op.snapshot().pending)
        op.sent(id, true)
        assertNull(op.snapshot().requestedTarget)
        assertEquals(HearingAidOutcome.CONFIRMED, op.snapshot().outcome)
        assertFalse(op.expire(id))
    }

    @Test fun cachedMatchingReplyCannotConfirmButLateFreshReplyCan() {
        val op = SwipeAmplificationOperation()
        val id = send(op, false)
        op.observed(false, fresh = false)
        assertTrue(op.expire(id))
        assertEquals(HearingAidOutcome.TELEMETRY_UNAVAILABLE, op.snapshot().outcome)
        op.observed(false)
        assertNull(op.snapshot().requestedTarget)
        assertEquals(HearingAidOutcome.CONFIRMED, op.snapshot().outcome)
    }

    @Test fun sendFailureRestoresPreviousRequestedValueWithoutClaimingConfirmation() {
        val op = SwipeAmplificationOperation()
        op.expire(send(op, false))
        val id = op.request(true, true)!!
        op.sendStarted(id)
        op.observed(true)
        op.sent(id, false)
        assertEquals(false, op.snapshot().requestedTarget)
        assertFalse(op.snapshot().pending)
        assertEquals(HearingAidOutcome.SEND_FAILED, op.snapshot().outcome)
        assertFalse(op.expire(id))
    }

    @Test fun initialFailureFallsBackToPeerAndNoOverlayRemains() {
        val op = SwipeAmplificationOperation()
        val id = op.request(false, true)!!
        op.sendStarted(id)
        op.sent(id, false)
        assertNull(op.snapshot().requestedTarget)
        assertEquals(HearingAidOutcome.SEND_FAILED, op.snapshot().outcome)
    }

    @Test fun oldConflictingReplyAndTimeoutCannotEraseNewIntent() {
        val op = SwipeAmplificationOperation()
        val old = send(op, false)
        op.expire(old)
        val current = send(op, true)
        op.observed(false)
        assertEquals(true, op.snapshot().requestedTarget)
        assertFalse(op.expire(old))
        op.sent(old, false)
        assertTrue(op.expire(current))
        assertEquals(true, op.snapshot().requestedTarget)
        op.observed(false) // New post-timeout telemetry is now authoritative.
        assertNull(op.snapshot().requestedTarget)
    }

    @Test fun resetRejectsOldCompletionAndStartsFreshConnection() {
        val op = SwipeAmplificationOperation()
        val old = send(op, true)
        op.reset()
        op.observed(true)
        op.sent(old, true)
        assertFalse(op.expire(old))
        assertNull(op.snapshot().requestedTarget)
        assertEquals(HearingAidOutcome.IDLE, op.snapshot().outcome)
        assertNotNull(op.request(false, true))
    }
}

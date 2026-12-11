package me.kavishdevar.librepods.data

import org.junit.Assert.*
import org.junit.Test

class HearingAidOperationTest {
    private fun send(operation: HearingAidOperation, id: Long, aid: Boolean = true, assist: Boolean = true) {
        operation.sendStarted(id, true)
        operation.sendStarted(id, false)
        operation.sent(id, aid, assist)
    }
    @Test fun explicitUnknownActionAndSinglePending() {
        val operation = HearingAidOperation()
        assertNotNull(operation.request(true, true))
        assertEquals(true, operation.snapshot().requestedTarget)
        assertNull(operation.request(false, true))
        assertTrue(operation.snapshot().pending)
    }
    @Test fun noEchoExpiresWithoutRevertingAndAllowsInverse() {
        val operation = HearingAidOperation()
        val first = operation.request(false, true)!!
        send(operation, first)
        assertTrue(operation.expire(first))
        assertEquals(false, operation.snapshot().requestedTarget)
        assertFalse(operation.snapshot().pending)
        assertEquals(HearingAidOutcome.TELEMETRY_UNAVAILABLE, operation.snapshot().outcome)
        assertEquals("Command sent; no status reply received.", operation.snapshot().message)
        assertNotNull(operation.request(true, true))
        assertEquals(true, operation.snapshot().requestedTarget)
    }
    @Test fun bothFreshFieldsRequiredNotCachedOrDuringSend() {
        val operation = HearingAidOperation()
        operation.observed(true, true)
        operation.observed(false, true)
        val id = operation.request(true, true)!!
        operation.observed(true, true)
        operation.observed(false, true)
        send(operation, id)
        assertTrue(operation.snapshot().pending)
        operation.observed(true, true)
        assertTrue(operation.snapshot().pending)
        operation.observed(false, true)
        assertFalse(operation.snapshot().pending)
        assertNull(operation.snapshot().requestedTarget)
    }
    @Test fun lateOldReplyCannotConfirmInverseAndOldTimeoutCannotExpireIt() {
        val operation = HearingAidOperation()
        val first = operation.request(false, true)!!
        send(operation, first)
        operation.expire(first)
        val replacement = operation.request(true, true)!!
        operation.sent(first, false, false)
        send(operation, replacement)
        operation.observed(true, false)
        operation.observed(false, false)
        assertFalse(operation.expire(first))
        assertTrue(operation.snapshot().pending)
        operation.observed(true, true)
        assertTrue(operation.snapshot().pending)
        operation.observed(false, true)
        assertFalse(operation.snapshot().pending)
    }
    @Test fun partialSendFailureIsDistinctAndNotPeerConfirmation() {
        for (aidSent in listOf(false, true)) {
            val operation = HearingAidOperation()
            val id = operation.request(true, true)!!
            send(operation, id, aidSent, !aidSent)
            assertFalse(operation.snapshot().pending)
            assertEquals(true, operation.snapshot().requestedTarget)
            assertEquals(HearingAidOutcome.PARTIAL_SEND_FAILED, operation.snapshot().outcome)
            operation.observed(true, true)
            operation.observed(false, true)
            assertEquals(true, operation.snapshot().requestedTarget)
        }
    }
    @Test fun totalFailureAndDisconnect() {
        val operation = HearingAidOperation()
        assertNull(operation.request(true, false))
        val id = operation.request(true, true)!!
        send(operation, id, false, false)
        assertEquals(HearingAidOutcome.SEND_FAILED, operation.snapshot().outcome)
        assertNull(operation.snapshot().requestedTarget)
        operation.reset()
        assertNull(operation.snapshot().requestedTarget)
        assertNull(operation.snapshot().message)
        assertFalse(operation.snapshot().pending)
        assertFalse(operation.expire(id))
        val replacement = operation.request(false, true)!!
        operation.sent(id, true, true)
        operation.observed(true, false)
        operation.observed(false, false)
        assertTrue(operation.snapshot().pending)
        send(operation, replacement)
        operation.observed(true, false)
        operation.observed(false, false)
        assertFalse(operation.snapshot().pending)
    }
    @Test fun unknownOrDisagreeingRepliesDoNotSettle() {
        val operation = HearingAidOperation()
        val id = operation.request(false, true)!!
        send(operation, id)
        operation.observed(true, null)
        operation.observed(false, false)
        assertTrue(operation.snapshot().pending)
        operation.observed(true, true)
        assertTrue(operation.snapshot().pending)
        assertTrue(operation.expire(id))
        operation.observed(true, false)
        assertNull(operation.snapshot().requestedTarget)
        assertEquals(HearingAidOutcome.CONFIRMED, operation.snapshot().outcome)
    }

    @Test fun immediateReplyBetweenPairedWritesIsNotLost() {
        val operation = HearingAidOperation()
        val id = operation.request(true, true)!!
        operation.sendStarted(id, true)
        operation.observed(true, true)
        operation.observed(false, true) // Assist send has not started: cannot count.
        operation.sendStarted(id, false)
        operation.sent(id, true, true)
        assertTrue(operation.snapshot().pending)
        operation.observed(false, true)
        assertEquals(HearingAidOutcome.CONFIRMED, operation.snapshot().outcome)
        assertFalse(operation.expire(id))
    }

    @Test fun immediatePairBeforeSendCompletionSettlesAfterTransportSuccess() {
        val operation = HearingAidOperation()
        val id = operation.request(true, true)!!
        operation.sendStarted(id, true)
        operation.observed(true, true)
        operation.sendStarted(id, false)
        operation.observed(false, true)
        assertEquals(HearingAidOutcome.SENDING, operation.snapshot().outcome)
        operation.sent(id, true, true)
        assertEquals(HearingAidOutcome.CONFIRMED, operation.snapshot().outcome)
    }

    @Test fun cachedMatchingReplayNeverConfirmsButLateFreshPairDoes() {
        val operation = HearingAidOperation()
        val id = operation.request(true, true)!!
        send(operation, id)
        operation.observed(true, true, fresh = false)
        operation.observed(false, true, fresh = false)
        assertTrue(operation.expire(id))
        operation.observed(true, true)
        assertEquals(true, operation.snapshot().requestedTarget)
        operation.observed(false, true)
        assertNull(operation.snapshot().requestedTarget)
        assertEquals(HearingAidOutcome.CONFIRMED, operation.snapshot().outcome)
    }

    @Test fun contradictoryLatePairReplacesRequestedOverlayWithPeerState() {
        val operation = HearingAidOperation()
        val id = operation.request(true, true)!!
        send(operation, id)
        operation.expire(id)
        operation.observed(true, false)
        operation.observed(false, false)
        assertNull(operation.snapshot().requestedTarget)
        assertNull(operation.snapshot().message)
        assertEquals(HearingAidOutcome.IDLE, operation.snapshot().outcome)
    }
}

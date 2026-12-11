package me.kavishdevar.librepods.services

import org.junit.Assert.*
import org.junit.Test

class ServiceRequestSafetyTest {
    @Test fun noEchoNeverClaimsTakeoverOrFollowUp() {
        val gate = HeadTrackingRequestGate()
        val token = gate.begin(7)!!
        repeat(100) {
            assertFalse(gate.claimTakeover(token, null))
            assertFalse(gate.claimFollowUp(token))
            assertNull(gate.begin(7))
        }
    }
    @Test fun confirmedNonOwnerHasOneTakeoverAndOneFollowUp() {
        val gate = HeadTrackingRequestGate()
        val token = gate.begin(7)!!
        assertTrue(gate.claimTakeover(token, 0))
        assertFalse(gate.claimTakeover(token, 0))
        assertTrue(gate.claimFollowUp(token))
        assertFalse(gate.claimFollowUp(token))
        assertNull(gate.begin(7))
    }
    @Test fun cancellationInvalidatesDelayedInitialStartRevision() {
        val gate = HeadTrackingRequestGate()
        val scheduled = gate.revision()
        gate.cancel()
        assertNotEquals(scheduled, gate.revision())
    }
    @Test fun concurrentDuplicateStartsAreSingleFlight() {
        val gate = HeadTrackingRequestGate()
        val successes = java.util.concurrent.atomic.AtomicInteger()
        val threads = List(20) { Thread { if (gate.begin(7) != null) successes.incrementAndGet() } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, successes.get())
    }
    @Test fun ownerNeedsNoTakeover() {
        val gate = HeadTrackingRequestGate()
        assertFalse(gate.claimTakeover(gate.begin(7)!!, 1))
    }
    @Test fun cancelRejectsLateCallbackEvenAfterRestartOnSameConnection() {
        val gate = HeadTrackingRequestGate()
        val old = gate.begin(7)!!
        assertTrue(gate.claimTakeover(old, 0))
        gate.cancel()
        val fresh = gate.begin(7)!!
        assertNotEquals(old, fresh)
        assertFalse(gate.isCurrent(old, 7))
        assertFalse(gate.claimFollowUp(old))
        assertFalse(gate.claimTakeover(old, 0))
        assertTrue(gate.isCurrent(fresh, 7))
    }
    @Test fun replacementGenerationInvalidatesPreviousRequest() {
        val gate = HeadTrackingRequestGate()
        val old = gate.begin(7)!!
        assertTrue(gate.claimTakeover(old, 0))
        val fresh = gate.begin(8)!!
        assertFalse(gate.isCurrent(old, 8))
        assertFalse(gate.claimFollowUp(old))
        assertFalse(gate.isCurrent(fresh, null))
        assertTrue(gate.claimTakeover(fresh, 0))
    }
    @Test fun notificationDeduplicatesRenderedContentAndResetsOnDisconnect() {
        val gate = NotificationContentGate()
        assertTrue(gate.changed("AirPods", "L: 80%", false))
        assertFalse(gate.changed("AirPods", "L: 80%", false))
        assertTrue(gate.changed("AirPods", "L: 79%", false))
        assertTrue(gate.changed("Renamed", "L: 79%", false))
        assertTrue(gate.changed("Renamed", "L: 79%", true))
        gate.clear()
        assertTrue(gate.changed("Renamed", "L: 79%", true))
    }
}

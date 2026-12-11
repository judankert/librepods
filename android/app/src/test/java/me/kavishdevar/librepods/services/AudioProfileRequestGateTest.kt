package me.kavishdevar.librepods.services

import me.kavishdevar.librepods.services.AudioProfileRequestGate.Intent.CONNECT
import me.kavishdevar.librepods.services.AudioProfileRequestGate.Intent.DISCONNECT
import me.kavishdevar.librepods.services.AudioProfileRequestGate.State
import org.junit.Assert.*
import org.junit.Test

class AudioProfileRequestGateTest {
    private val gate = AudioProfileRequestGate<String>()
    private fun begin(profile: Int = 2, generation: Long = 1, device: String = "peer",
                      intent: AudioProfileRequestGate.Intent = CONNECT) =
        gate.begin(profile, generation, device, intent)!!

    @Test fun identicalRequestsAreSingleFlightPerProfile() {
        val first = begin()
        repeat(32) { assertNull(gate.begin(2, 1, "peer", CONNECT)) }
        assertNotNull(gate.begin(1, 1, "peer", CONNECT))
        assertTrue(gate.isCurrent(first, 1, "peer"))
    }

    @Test fun alreadyDesiredAndTransitioningStatesNeverMutatePolicy() {
        assertFalse(AudioProfileRequestGate.needsMutation(CONNECT, State.CONNECTED))
        assertFalse(AudioProfileRequestGate.needsMutation(CONNECT, State.CONNECTING))
        assertFalse(AudioProfileRequestGate.needsMutation(DISCONNECT, State.DISCONNECTED))
        assertFalse(AudioProfileRequestGate.needsMutation(DISCONNECT, State.DISCONNECTING))
        assertTrue(AudioProfileRequestGate.needsMutation(CONNECT, State.DISCONNECTED))
        assertTrue(AudioProfileRequestGate.needsMutation(CONNECT, State.DISCONNECTING))
        assertTrue(AudioProfileRequestGate.needsMutation(DISCONNECT, State.CONNECTED))
        assertTrue(AudioProfileRequestGate.needsMutation(DISCONNECT, State.CONNECTING))
    }

    @Test fun oppositeIntentImmediatelySupersedesCallback() {
        val connecting = begin()
        val disconnecting = begin(intent = DISCONNECT)
        assertFalse(gate.isCurrent(connecting, 1, "peer"))
        assertTrue(gate.isCurrent(disconnecting, 1, "peer"))
        assertFalse(gate.release(connecting))
        assertFalse(gate.expire(connecting))
        assertTrue(gate.isCurrent(disconnecting, 1, "peer"))
        val replacement = begin()
        assertFalse(gate.isCurrent(disconnecting, 1, "peer"))
        assertTrue(gate.isCurrent(replacement, 1, "peer"))
    }

    @Test fun capturedSessionAndPeerMustBothMatch() {
        val old = begin()
        assertFalse(gate.isCurrent(old, 2, "peer"))
        assertFalse(gate.isCurrent(old, 1, "replacement"))
        assertFalse(gate.isCurrent(old, null, "peer"))
        assertFalse(gate.isCurrent(old, 1, null))
        val next = begin(generation = 2, device = "replacement")
        assertFalse(gate.isCurrent(old, 1, "peer"))
        assertTrue(gate.isCurrent(next, 2, "replacement"))
    }

    @Test fun completionAndRejectedAcquisitionAllowRetryButInvalidateOldCallback() {
        val completed = begin()
        assertTrue(gate.release(completed))
        assertFalse(gate.isCurrent(completed, 1, "peer"))
        val retry = begin()
        assertFalse(gate.release(completed))
        assertTrue(gate.isCurrent(retry, 1, "peer"))
    }

    @Test fun missingCallbackExpiresAndLateTimeoutCannotClearRetry() {
        val missing = begin()
        assertTrue(gate.expire(missing))
        val retry = begin()
        assertFalse(gate.isCurrent(missing, 1, "peer"))
        assertFalse(gate.expire(missing))
        assertTrue(gate.isCurrent(retry, 1, "peer"))
    }

    @Test fun resetCancelsBothProfilesWithoutReusingRevision() {
        val a2dp = begin()
        val headset = begin(profile = 1)
        gate.reset()
        assertFalse(gate.isCurrent(a2dp, 1, "peer"))
        assertFalse(gate.isCurrent(headset, 1, "peer"))
        val next = begin()
        assertTrue(next.revision > headset.revision)
        assertFalse(gate.expire(a2dp))
        assertTrue(gate.isCurrent(next, 1, "peer"))
    }

    @Test fun shutdownIsFailClosedEvenAfterReset() {
        val old = begin()
        gate.shutdown()
        gate.reset()
        assertFalse(gate.isCurrent(old, 1, "peer"))
        assertNull(gate.begin(2, 2, "peer", CONNECT))
    }

    @Test fun cleanupRunsForStalePermissionDeniedAndAlreadyDesiredNoOps() {
        var closed = 0
        var mutations = 0
        val stale = begin()
        begin(intent = DISCONNECT)
        AudioProfileRequestGate.withProxyCleanup({ closed++ }) {
            if (gate.isCurrent(stale, 1, "peer")) mutations++
        }
        AudioProfileRequestGate.withProxyCleanup({ closed++ }) {
            val permissionGranted = false
            if (permissionGranted) mutations++
        }
        AudioProfileRequestGate.withProxyCleanup({ closed++ }) {
            if (AudioProfileRequestGate.needsMutation(CONNECT, State.CONNECTED)) mutations++
        }
        assertEquals(3, closed)
        assertEquals(0, mutations)
    }

    @Test fun reflectionExceptionStillClosesProxyAndFinallyReleasesRequest() {
        val request = begin()
        var closed = 0
        try {
            try {
                AudioProfileRequestGate.withProxyCleanup({ closed++ }) {
                    throw ReflectiveOperationException("connect failed")
                }
            } finally {
                gate.release(request)
            }
            fail("Exception should propagate")
        } catch (_: ReflectiveOperationException) { }
        assertEquals(1, closed)
        assertNotNull(gate.begin(2, 1, "peer", CONNECT))
    }

    @Test fun closeExceptionDoesNotPreventOuterFinallyRelease() {
        val request = begin()
        try {
            try {
                AudioProfileRequestGate.withProxyCleanup({ throw IllegalStateException("close failed") }) { Unit }
            } finally {
                gate.release(request)
            }
            fail("Exception should propagate")
        } catch (_: IllegalStateException) { }
        assertNotNull(gate.begin(2, 1, "peer", CONNECT))
    }

    @Test fun concurrentDuplicateRequestsHaveOneAcquisitionOwner() {
        val start = java.util.concurrent.CountDownLatch(1)
        val tokens = java.util.Collections.synchronizedList(mutableListOf<AudioProfileRequestGate.Token<String>>())
        val workers = (1..8).map {
            kotlin.concurrent.thread {
                start.await()
                gate.begin(2, 1, "peer", CONNECT)?.let { token -> tokens.add(token) }
            }
        }
        start.countDown()
        workers.forEach { it.join() }
        assertEquals(1, tokens.size)
    }
}

package me.kavishdevar.librepods.bluetooth

import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class ConnectionSafetyTest {
    @Test fun optionalChannelRetryCanCaptureOnlyTheLivePublishedGeneration() {
        val guard = ConnectionSessionGuard()
        assertNull(guard.currentGeneration())
        val attempt = guard.beginAttempt()!!
        assertNull(guard.currentGeneration())
        assertTrue(guard.publish(attempt))
        assertEquals(attempt, guard.currentGeneration())
        assertTrue(guard.invalidate(attempt))
        assertNull(guard.currentGeneration())
        val next = guard.beginAttempt()!!
        assertTrue(guard.publish(next))
        assertEquals(next, guard.currentGeneration())
        assertFalse(guard.isCurrent(attempt))
        guard.shutdown()
        assertNull(guard.currentGeneration())
    }

    @Test fun onlyOneAttemptCanBeInFlightAndOnlyOwnerCanPublishOrFail() {
        val guard = ConnectionSessionGuard()
        val first = guard.beginAttempt()!!
        assertNull(guard.beginAttempt())
        assertFalse(guard.publish(first + 1))
        assertTrue(guard.publish(first))
        val second = guard.beginAttempt()!!
        assertFalse(guard.fail(first))
        assertTrue(guard.publish(second))
        assertFalse(guard.isCurrent(first))
        assertTrue(guard.isCurrent(second))
    }

    @Test fun staleReaderCannotInvalidateReplacementGeneration() {
        val guard = ConnectionSessionGuard()
        val old = guard.beginAttempt()!!
        assertTrue(guard.publish(old))
        val newer = guard.beginAttempt()!!
        assertTrue(guard.publish(newer))
        assertFalse(guard.invalidate(old))
        assertTrue(guard.isCurrent(newer))
        assertTrue(guard.invalidate(newer))
    }

    @Test fun blockingConnectTimeoutClosesSocketAndReturnsWithinBound() {
        val closed = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val socket = Closeable { closed.set(true) }
        val start = System.nanoTime()
        try {
            BlockingSocketConnect.connect(socket, 80) {
                entered.countDown()
                while (!closed.get()) Thread.sleep(5)
            }
            fail("expected timeout")
        } catch (_: TimeoutException) { }
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        assertTrue(closed.get())
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1000)
    }

    @Test fun blockingConnectReturnsAndPropagatesConnectorFailure() {
        var connected = false
        BlockingSocketConnect.connect(Closeable {}, 1000) { connected = true }
        assertTrue(connected)
        try {
            BlockingSocketConnect.connect(Closeable {}, 1000) { throw IllegalStateException("connect failed") }
            fail("expected connector failure")
        } catch (e: IllegalStateException) { assertEquals("connect failed", e.message) }
    }

    @Test fun shutdownPreventsInFlightAttemptFromPublishingAndClosesItsSocket() {
        val guard = ConnectionSessionGuard()
        val attempt = guard.beginAttempt()!!
        val closed = AtomicBoolean(false)
        val socket = Closeable { closed.set(true) }
        assertTrue(guard.trackPendingSocket(attempt, socket))

        guard.shutdown()

        assertTrue(closed.get())
        assertFalse(guard.publish(attempt))
        assertNull(guard.beginAttempt())
        assertFalse(guard.isCurrent(attempt))
    }

    @Test fun shutdownClosesPendingSocketForPublishedGeneration() {
        val guard = ConnectionSessionGuard()
        val generation = guard.beginAttempt()!!
        assertTrue(guard.publish(generation))
        val closed = AtomicBoolean(false)
        val socket = Closeable { closed.set(true) }
        assertTrue(guard.trackActiveSocket(generation, socket))

        guard.shutdown()

        assertTrue(closed.get())
        assertFalse(guard.isCurrent(generation))
        assertFalse(guard.trackActiveSocket(generation, Closeable {}))
    }

    @Test fun disconnectClosesPendingOptionalChannelWithoutStoppingFutureAttempts() {
        val guard = ConnectionSessionGuard()
        val generation = guard.beginAttempt()!!
        assertTrue(guard.publish(generation))
        val closed = AtomicBoolean(false)
        assertTrue(guard.trackActiveSocket(generation, Closeable { closed.set(true) }))
        assertTrue(guard.invalidate(generation))
        assertTrue(closed.get())
        assertNotNull(guard.beginAttempt())
    }

    @Test fun interruptedBlockingConnectClosesSocketAndRetainsInterruptStatus() {
        val entered = CountDownLatch(1)
        val closed = AtomicBoolean(false)
        val interrupted = AtomicBoolean(false)
        val socket = Closeable { closed.set(true) }
        val worker = Thread {
            try {
                BlockingSocketConnect.connect(socket, 5000) {
                    entered.countDown()
                    while (!closed.get()) Thread.sleep(5)
                }
            } catch (_: InterruptedException) {
                interrupted.set(Thread.currentThread().isInterrupted)
            }
        }
        worker.start()
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        worker.interrupt()
        worker.join(1000)
        assertFalse(worker.isAlive)
        assertTrue(closed.get())
        assertTrue(interrupted.get())
    }

}

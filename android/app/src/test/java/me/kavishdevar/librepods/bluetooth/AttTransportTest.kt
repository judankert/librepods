package me.kavishdevar.librepods.bluetooth

import org.junit.Assert.*
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch

class AttTransportTest {
    private class Packets : InputStream() {
        val packets = LinkedBlockingQueue<ByteArray>()
        override fun read(): Int = error("bulk PDU reads only")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val p = packets.take()
            if (p.isEmpty()) return -1
            require(p.size <= len)
            p.copyInto(b, off)
            return p.size
        }
        fun offer(vararg bytes: Int) { packets.put(ByteArray(bytes.size) { bytes[it].toByte() }) }
        override fun close() { packets.offer(byteArrayOf()) }
    }
    private class Fixture {
        val input = Packets()
        val writes = LinkedBlockingQueue<ByteArray>()
        val values = LinkedBlockingQueue<Pair<Int, ByteArray>>()
        val events = LinkedBlockingQueue<AttTransport.Event>()
        val bearerClosed = CountDownLatch(1)
        // Wait for the close callback, not a racy flag after a waiter was notified.
        fun closed() = bearerClosed.await(1, TimeUnit.SECONDS)
        var failOutput = false
        val transport = AttTransport(7, input, object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()))
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (failOutput) throw IOException("test")
                writes.put(b.copyOfRange(off, off + len))
            }
        }, { input.close(); bearerClosed.countDown() }, { h, v -> values.put(h to v) }, trace = { events.put(it) })
        init { transport.start() }
        fun tx(): ByteArray = writes.poll(1, TimeUnit.SECONDS) ?: error("missing TX")
        fun value(): Pair<Int, ByteArray> = values.poll(1, TimeUnit.SECONDS) ?: error("missing value")
        fun <T> cleanup(body: Fixture.() -> T): T = try { body() } finally { transport.close() }
    }
    private fun <T> async(body: () -> T): FutureTask<T> = FutureTask<T> { body() }.also {
        Thread(it).also { t -> t.isDaemon = true; t.start() }
    }
    private fun <T> FutureTask<T>.result(): T = get(1, TimeUnit.SECONDS)

    @Test fun indicationsKnownAndUnknownAreAcknowledgedWithFullHandle() = Fixture().cleanup {
        for (h in listOf(0x2A, 0x0064, 0xABCD)) {
            input.offer(0x1D, h and 255, h shr 8, 0x77)
            assertArrayEquals(byteArrayOf(0x1E), tx())
            val v = value()
            assertEquals(h, v.first)
            assertArrayEquals(byteArrayOf(0x77), v.second)
        }
    }
    @Test fun indicationAckDoesNotWaitForPendingReadOrWrite() = Fixture().cleanup {
        for (write in listOf(false, true)) {
            val request = async { if (write) transport.write(0x2A, byteArrayOf(1)) else transport.read(0x2A) }
            tx()
            input.offer(0x1D, 0xEF, 0xBE, 0x44)
            assertArrayEquals(byteArrayOf(0x1E), tx())
            assertEquals(0xBEEF, value().first)
            assertFalse(request.isDone)
            if (write) input.offer(0x13) else input.offer(0x0B, 0x55)
            assertTrue(request.result().success)
        }
    }
    @Test fun notificationsDispatchWithoutAckAndMalformedIndicationsDoNotAck() = Fixture().cleanup {
        input.offer(0x1D, 0x18)
        input.offer(0x1B, 0x18, 0x01, 0x55)
        val v = value()
        assertEquals(0x118, v.first)
        assertArrayEquals(byteArrayOf(0x55), v.second)
        assertNull(writes.poll(50, TimeUnit.MILLISECONDS))
    }
    @Test fun concurrentReadsAndWritesHaveOnlyOneOutstandingTransaction() = Fixture().cleanup {
        val first = async { transport.read(0x1234, origin = "first") }
        assertArrayEquals(byteArrayOf(0x0A, 0x34, 0x12), tx())
        val second = async { transport.write(0x2345, byteArrayOf(0x66), origin = "second") }
        val third = async { transport.read(0x3456, origin = "third") }
        assertNull(writes.poll(50, TimeUnit.MILLISECONDS))
        input.offer(0x0B, 0x11)
        assertArrayEquals(byteArrayOf(0x11), first.result().value)
        repeat(2) {
            val sent = tx()
            assertNull(writes.poll(50, TimeUnit.MILLISECONDS))
            if (sent[0] == 0x12.toByte()) input.offer(0x13) else input.offer(0x0B, 0x22)
        }
        assertTrue(second.result().success)
        assertTrue(third.result().success)
        val completed = events.filter { it.phase == "complete" }
        assertEquals(3, completed.size)
        assertEquals(3, completed.map { it.txid }.distinct().size)
        assertTrue(completed.all { it.sid == 7L && it.durationNanos != null })
    }
    @Test fun errorResponseMatchesBothRequestOpcodeAndFullHandle() = Fixture().cleanup {
        val request = async { transport.read(0x1234) }
        tx()
        input.offer(0x01, 0x12, 0x34, 0x12, 0x05)
        input.offer(0x01, 0x0A, 0x34, 0x00, 0x05)
        // A notification acts as a deterministic reader barrier for both unmatched errors.
        input.offer(0x1B, 0x18, 0x00, 1)
        value()
        assertFalse(request.isDone)
        input.offer(0x01, 0x0A, 0x34, 0x12, 0x05)
        assertEquals("att-error:5", request.result().error)
        assertTrue(transport.isOpen)
        val next = async { transport.write(0x2A, byteArrayOf(2)) }
        tx()
        input.offer(0x01, 0x12, 0x2A, 0, 3)
        assertEquals("att-error:3", next.result().error)
        assertTrue(events.any { it.phase == "rx" && it.errorCode == 5 })
    }
    @Test fun timeoutClosesBearerAndLateResponseCannotServeNewRequest() = Fixture().cleanup {
        val request = async { transport.read(0x18, timeoutMillis = 80) }
        tx()
        assertEquals("timeout", request.result().error)
        assertTrue(closed())
        input.offer(0x0B, 0x7F)
        assertFalse(transport.read(0x2A).success)
        assertFalse(transport.write(0x2A, byteArrayOf(1)).success)
        assertNull(writes.poll(50, TimeUnit.MILLISECONDS))
    }
    @Test fun eofWakesPendingWithoutWaitingForRequestTimeout() = Fixture().cleanup {
        val request = async { transport.read(0x18, timeoutMillis = 5000) }
        tx()
        input.close()
        assertEquals("eof", request.result().error)
        assertTrue(closed())
        assertFalse(transport.write(0x18, byteArrayOf(1)).success)
    }
    @Test fun explicitCloseWakesPendingAndQueuedRequestsAndPreventsWrites() = Fixture().cleanup {
        val first = async { transport.read(0x18, timeoutMillis = 5000) }
        tx()
        val second = async { transport.write(0x2A, byteArrayOf(1)) }
        transport.close("test-close")
        assertEquals("test-close", first.result().error)
        assertFalse(second.result().success)
        assertNull(writes.poll(50, TimeUnit.MILLISECONDS))
    }
    @Test fun ackOutputFailureInvalidatesPendingRequest() = Fixture().cleanup {
        val request = async { transport.read(0x18) }
        tx()
        failOutput = true
        input.offer(0x1D, 0xFE, 0xCA, 1)
        assertEquals("output-io", request.result().error)
        assertTrue(closed())
        assertNull(values.poll(50, TimeUnit.MILLISECONDS))
    }
    @Test fun requestOutputFailureInvalidatesBearer() = Fixture().cleanup {
        failOutput = true
        assertEquals("output-io", transport.write(0x18, byteArrayOf(1)).error)
        assertTrue(closed())
        val failure = events.single { it.phase == "tx-io-error" }
        assertTrue(failure.cause is IOException)
        assertEquals("test", failure.cause!!.message)
        assertEquals(0x12, failure.opcode)
        assertEquals(0x18, failure.handle)
        assertEquals(4, failure.pduLength)
        assertNotNull(failure.txid)
    }
    @Test fun unsolicitedResponsesAreNotQueuedAndPayloadsAreCopied() = Fixture().cleanup {
        input.offer(0x0B, 0x77)
        input.offer(0x1B, 0x18, 0, 0x66)
        val old = value().second
        old[0] = 0
        val request = async { transport.read(0x18) }
        tx()
        assertFalse(request.isDone)
        val packet = byteArrayOf(0x0B, 0x22)
        input.packets.put(packet)
        val result = request.result()
        packet[1] = 0
        assertArrayEquals(byteArrayOf(0x22), result.value)
        input.offer(0x1B, 0x18, 0, 0x33)
        assertArrayEquals(byteArrayOf(0x33), value().second)
    }
    @Test fun replacementTransportDoesNotReuseOldResponseOrWriteOldBearer() {
        val old = Fixture()
        val replacement = Fixture()
        try {
            old.transport.close("replaced")
            old.input.offer(0x0B, 0x11)
            val request = async { replacement.transport.read(0x18) }
            replacement.tx()
            assertFalse(request.isDone)
            replacement.input.offer(0x0B, 0x22)
            assertArrayEquals(byteArrayOf(0x22), request.result().value)
            assertFalse(old.transport.write(0x18, byteArrayOf(1)).success)
            assertNull(old.writes.poll(50, TimeUnit.MILLISECONDS))
        } finally { old.transport.close(); replacement.transport.close() }
    }
    @Test fun closeDoesNotWaitForBlockedOutputOrRequestLocks() {
        val input = Packets()
        val entered = java.util.concurrent.CountDownLatch(1)
        val released = java.util.concurrent.CountDownLatch(1)
        val transport = AttTransport(8, input, object : OutputStream() {
            override fun write(b: Int) { entered.countDown(); released.await(); throw IOException("closed") }
        }, { released.countDown(); input.close() })
        transport.start()
        val request = async { transport.read(0x18, 5000) }
        try {
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            async { transport.close("blocked-output-close") }.result()
            assertFalse(request.result().success)
        } finally { released.countDown(); transport.close() }
    }
    @Test fun inputIoFailureWakesPendingRequest() {
        val packets = Packets()
        val writes = LinkedBlockingQueue<ByteArray>()
        val events = LinkedBlockingQueue<AttTransport.Event>()
        val transport = AttTransport(9, object : InputStream() {
            override fun read(): Int = error("bulk reads")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                packets.read(b, off, len)
                throw IOException("test input failure")
            }
        }, object : OutputStream() {
            override fun write(b: Int) { writes.put(byteArrayOf(b.toByte())) }
            override fun write(b: ByteArray) { writes.put(b.copyOf()) }
        }, { packets.close() }, trace = { events.put(it) })
        transport.start()
        try {
            val request = async { transport.read(0x18, 5000) }
            assertNotNull(writes.poll(1, TimeUnit.SECONDS))
            packets.offer(0x0B, 1)
            assertEquals("input-io", request.result().error)
            val failure = events.single { it.phase == "rx-io-error" }
            assertTrue(failure.cause is IOException)
            assertEquals("test input failure", failure.cause!!.message)
            assertEquals(0x18, failure.handle)
            assertNotNull(failure.txid)
        } finally { transport.close() }
    }
    @Test fun queuedWriteTakesAnImmutableCopyBeforeWaitingForRequestMutex() = Fixture().cleanup {
        val first = async { transport.read(0x18) }
        tx()
        val data = byteArrayOf(0x66)
        val second = async { transport.write(0x2A, data) }
        input.offer(0x0B, 1)
        first.result()
        val sent = tx()
        data[0] = 0
        assertArrayEquals(byteArrayOf(0x12, 0x2A, 0, 0x66), sent)
        input.offer(0x13)
        assertTrue(second.result().success)
    }

}

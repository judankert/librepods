package me.kavishdevar.librepods.bluetooth

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class PeerControlStateTest {
    @Test fun cachedReplayIsNotFreshPeerDelivery() {
        val replay = mutableListOf<Int?>()
        val received = mutableListOf<Int?>()
        val store = PeerControlState<String, String>(
            replayNotify = { _, _, value -> replay.add(value?.first()?.toInt()) }
        ) { _, _, value -> received.add(value?.first()?.toInt()) }
        store.receive("aid", byteArrayOf(1))
        store.register("aid", "ui")
        store.register("aid", "ui")
        assertEquals(listOf(1), replay)
        assertTrue(received.isEmpty())
        store.receive("aid", byteArrayOf(1))
        assertEquals(listOf(1), received)
        store.reset()
        assertEquals(listOf(1, null), received)
    }

    @Test fun changedValuesReplaceRatherThanAppend() {
        val store = PeerControlState<String, String> { _, _, _ -> }
        store.receive("aid", byteArrayOf(1))
        store.receive("aid", byteArrayOf(2))
        store.receive("aid", byteArrayOf(1))
        assertEquals(1, store.snapshot().size)
        assertArrayEquals(byteArrayOf(1), store.get("aid"))
    }

    @Test fun disconnectInvalidatesValuesButPreservesSubscriptions() {
        val events = mutableListOf<Int?>()
        val store = PeerControlState<String, String> { _, _, value -> events.add(value?.first()?.toInt()) }
        store.register("aid", "ui")
        store.receive("aid", byteArrayOf(1))
        store.reset()
        assertTrue(store.snapshot().isEmpty())
        store.receive("aid", byteArrayOf(2))
        assertEquals(listOf(null, 1, null, 2), events)
    }

    @Test fun registrationReplaysLatestConfirmedValueOnce() {
        val events = mutableListOf<Int?>()
        val store = PeerControlState<String, String> { _, _, value -> events.add(value?.first()?.toInt()) }
        store.receive("aid", byteArrayOf(2))
        store.register("aid", "ui")
        store.register("aid", "ui")
        store.receive("aid", byteArrayOf(1))
        assertEquals(listOf(2, 1), events)
    }

    @Test fun removedObserverGetsNeitherResetNorReconnectUpdates() {
        var deliveries = 0
        val store = PeerControlState<String, String> { _, _, _ -> deliveries++ }
        store.register("aid", "old-ui")
        store.remove("aid", "old-ui")
        store.reset()
        store.receive("aid", byteArrayOf(1))
        assertEquals(1, deliveries)
    }

    @Test fun observersSeeUpdatedCacheNotPreviousValue() {
        lateinit var store: PeerControlState<String, String>
        store = PeerControlState { key, _, value -> assertArrayEquals(value, store.get(key)) }
        store.register("aid", "ui")
        store.receive("aid", byteArrayOf(1))
        store.receive("aid", byteArrayOf(2))
        store.reset()
    }

    @Test fun sourceSnapshotsAndObserverPayloadsCannotMutateCache() {
        val store = PeerControlState<String, String> { _, _, value -> value?.set(0, 99) }
        store.register("aid", "ui")
        val value = byteArrayOf(1)
        store.receive("aid", value)
        value[0] = 2
        store.snapshot().getValue("aid")[0] = 3
        store.get("aid")!![0] = 4
        assertArrayEquals(byteArrayOf(1), store.get("aid"))
    }

    @Test fun registerReceiveAndResetStayOrderedAcrossThreads() {
        val start = CountDownLatch(1)
        var last: ByteArray? = null
        val store = PeerControlState<String, String> { _, _, value -> last = value }
        store.register("aid", "ui")
        val workers = (1..4).map { worker -> thread {
            start.await()
            repeat(100) { if (it % 9 == 0) store.reset() else store.receive("aid", byteArrayOf(worker.toByte())) }
        } }
        start.countDown()
        workers.forEach { it.join() }
        assertArrayEquals(store.get("aid"), last)
        store.receive("aid", byteArrayOf(7))
        assertArrayEquals(byteArrayOf(7), last)
    }
}

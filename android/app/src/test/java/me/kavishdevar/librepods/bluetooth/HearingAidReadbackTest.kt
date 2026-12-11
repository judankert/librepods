package me.kavishdevar.librepods.bluetooth

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class HearingAidReadbackTest {
    private val payload = ByteArray(104) { it.toByte() }
    private fun <T> async(block: () -> T): FutureTask<T> = FutureTask<T> { block() }.also {
        Thread(it).also { t -> t.isDaemon = true; t.start() }
    }
    private fun await(latch: CountDownLatch) = assertTrue(latch.await(2, TimeUnit.SECONDS))

    @Test fun ackAloneNeverStoresAndFreshReadConfirms() {
        var stored: ByteArray? = null
        var reads = 0
        val result = HearingAidReadback().writeWithReadback(payload, { true }, {
            assertArrayEquals(payload, it)
            assertNull(stored)
            AttTransport.Result()
        }, {
            assertNull(stored)
            reads++
            AttTransport.Result(payload.copyOf())
        }, { stored = it; true })
        assertEquals(HearingAidReadbackOutcome.CONFIRMED, result.outcome)
        assertEquals(1, reads)
        assertArrayEquals(payload, stored)
        assertTrue(result.message.isNotEmpty())
    }

    @Test fun mismatchStoresActualBytesNotSubmittedBytes() {
        val actual = payload.copyOf().also { it[48] = 42 }
        var stored: ByteArray? = null
        val result = HearingAidReadback().writeWithReadback(payload, { true },
            { AttTransport.Result() }, { AttTransport.Result(actual) }, { stored = it; true })
        assertEquals(HearingAidReadbackOutcome.MISMATCH, result.outcome)
        assertArrayEquals(actual, stored)
        actual[0] = 99
        assertEquals(payload[0], stored!![0])
    }

    @Test fun readEnvelopeAndUneditedExtensionAreNotSettingsMismatches() {
        val submitted = payload.copyOf().also { it[2] = 0x64 }
        val actual = payload.copyOf(108).also { it[2] = 0x60; it[107] = 42 }
        val result = HearingAidReadback().writeWithReadback(submitted, { true },
            { AttTransport.Result() }, { AttTransport.Result(actual) }, { true })
        assertEquals(HearingAidReadbackOutcome.CONFIRMED, result.outcome)
    }

    @Test fun ackFailureNeverReadsOrStores() {
        val result = HearingAidReadback().writeWithReadback(payload, { true },
            { AttTransport.Result(error = "att-error:3") }, { error("must not read") }, { error("must not store") })
        assertEquals(HearingAidReadbackOutcome.ACK_FAILED, result.outcome)
        assertTrue(result.message.contains("att-error:3"))
    }

    @Test fun readbackFailureNeverStores() {
        for (readResult in listOf(AttTransport.Result(error = "att-error:2"),
            AttTransport.Result(), AttTransport.Result(ByteArray(103)))) {
            val result = HearingAidReadback().writeWithReadback(payload, { true },
                { AttTransport.Result() }, { readResult }, { error("must not store") })
            assertEquals(HearingAidReadbackOutcome.READBACK_FAILED, result.outcome)
        }
    }

    @Test fun staleSessionBeforeWriteRejectsWithoutIo() {
        val result = HearingAidReadback().writeWithReadback(payload, { false },
            { error("must not write") }, { error("must not read") }, { error("must not store") })
        assertEquals(HearingAidReadbackOutcome.SESSION_UNAVAILABLE, result.outcome)
    }

    @Test fun invalidPayloadRejectsWithoutIo() {
        val result = HearingAidReadback().writeWithReadback(ByteArray(103), { true },
            { error("must not write") }, { error("must not read") }, { error("must not store") })
        assertEquals(HearingAidReadbackOutcome.INVALID_PAYLOAD, result.outcome)
    }

    @Test fun sessionReplacementAfterAckDoesNotReadAnotherBearer() {
        var live = true
        val result = HearingAidReadback().writeWithReadback(payload, { live },
            { live = false; AttTransport.Result() }, { error("must not read") }, { error("must not store") })
        assertEquals(HearingAidReadbackOutcome.READBACK_FAILED, result.outcome)
    }

    @Test fun replacementDuringReadAndRejectedStoreCannotConfirm() {
        var live = true
        val result = HearingAidReadback().writeWithReadback(payload, { live },
            { AttTransport.Result() }, { live = false; AttTransport.Result(payload) }, { error("must not store") })
        assertEquals(HearingAidReadbackOutcome.READBACK_FAILED, result.outcome)
        val rejected = HearingAidReadback().writeWithReadback(payload, { true },
            { AttTransport.Result() }, { AttTransport.Result(payload) }, { false })
        assertEquals(HearingAidReadbackOutcome.READBACK_FAILED, rejected.outcome)
    }

    @Test fun olderReadMustStoreBeforeNewWriteAndReadback() {
        val session = HearingAidReadback()
        val oldReadReturned = CountDownLatch(1)
        val releaseOldStore = CountDownLatch(1)
        val writeStarted = CountDownLatch(1)
        val attemptingWrite = CountDownLatch(1)
        var stored: ByteArray? = null
        val old = async {
            session.ordered {
                oldReadReturned.countDown()
                await(releaseOldStore)
                stored = ByteArray(104)
            }
        }
        await(oldReadReturned)
        val write = async {
            attemptingWrite.countDown()
            session.writeWithReadback(payload, { true }, {
                writeStarted.countDown()
                AttTransport.Result()
            }, { AttTransport.Result(payload) }, { stored = it; true })
        }
        try {
            await(attemptingWrite)
            assertFalse(writeStarted.await(100, TimeUnit.MILLISECONDS))
        } finally { releaseOldStore.countDown() }
        old.get(2, TimeUnit.SECONDS)
        assertEquals(HearingAidReadbackOutcome.CONFIRMED, write.get(2, TimeUnit.SECONDS).outcome)
        assertArrayEquals(payload, stored)
    }

    @Test fun concurrentReadCannotInterleaveBetweenWriteAckAndReadbackStore() {
        val session = HearingAidReadback()
        val ack = CountDownLatch(1)
        val releaseReadback = CountDownLatch(1)
        val competingRead = CountDownLatch(1)
        val attemptingRead = CountDownLatch(1)
        val write = async {
            session.writeWithReadback(payload, { true }, { ack.countDown(); AttTransport.Result() }, {
                await(releaseReadback)
                AttTransport.Result(payload)
            }, { true })
        }
        await(ack)
        val other = async {
            attemptingRead.countDown()
            session.ordered { competingRead.countDown() }
        }
        try {
            await(attemptingRead)
            assertFalse(competingRead.await(100, TimeUnit.MILLISECONDS))
        } finally { releaseReadback.countDown() }
        assertEquals(HearingAidReadbackOutcome.CONFIRMED, write.get(2, TimeUnit.SECONDS).outcome)
        other.get(2, TimeUnit.SECONDS)
    }

    @Test fun mismatchAndOperationErrorsDoNotInvalidateOrderingSession() {
        val session = HearingAidReadback()
        for (readResult in listOf(AttTransport.Result(ByteArray(104)), AttTransport.Result(error = "att-error:2"))) {
            session.writeWithReadback(payload, { true }, { AttTransport.Result() }, { readResult }, { true })
            val next = session.writeWithReadback(payload, { true },
                { AttTransport.Result() }, { AttTransport.Result(payload) }, { true })
            assertEquals(HearingAidReadbackOutcome.CONFIRMED, next.outcome)
        }
    }
}

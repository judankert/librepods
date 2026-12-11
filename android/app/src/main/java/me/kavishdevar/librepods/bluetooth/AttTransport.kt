package me.kavishdevar.librepods.bluetooth

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One captured L2CAP bearer. InputStream.read must return one complete ATT PDU. */
class AttTransport(
    val sid: Long,
    private val input: InputStream,
    private val output: OutputStream,
    private val closeBearer: () -> Unit,
    private val onValue: (Int, ByteArray) -> Unit = { _, _ -> },
    private val onClosed: (String) -> Unit = {},
    private val trace: (Event) -> Unit = {}
) {
    data class Event(val sid: Long, val txid: Long?, val opcode: Int?, val handle: Int?,
                     val length: Int, val timeNanos: Long, val durationNanos: Long?,
                     val origin: String, val phase: String, val errorCode: Int? = null,
                     val pduLength: Int = 0, val errorRequestOpcode: Int? = null,
                     val cause: Throwable? = null)
    data class Result(val value: ByteArray? = null, val error: String? = null) {
        val success: Boolean get() = error == null
    }
    private class Pending(val id: Long, val opcode: Int, val response: Int,
                          val handle: Int, val origin: String, val started: Long) {
        var result: Result? = null
    }
    private val requestMutex = ReentrantLock()
    private val sendMutex = ReentrantLock()
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val monitor = Object()
    private val ids = AtomicLong()
    @Volatile private var closed = false
    private var pending: Pending? = null
    private var started = false
    val isOpen: Boolean get() = !closed

    fun start() {
        synchronized(monitor) {
            if (started || closed) return
            started = true
        }
        Thread({ readLoop() }, "ATT-Reader-$sid").also { it.isDaemon = true; it.start() }
    }

    private fun emit(phase: String, opcode: Int? = null, handle: Int? = null,
                     length: Int = 0, p: Pending? = null, errorCode: Int? = null,
                     origin: String = p?.origin ?: "reader", pduLength: Int = 0,
                     errorRequestOpcode: Int? = null, cause: Throwable? = null) {
        val now = System.nanoTime()
        runCatching { trace(Event(sid, p?.id, opcode, handle, length, now,
            p?.let { now - it.started }, origin, phase, errorCode, pduLength, errorRequestOpcode, cause)) }
    }

    fun read(handle: Int, timeoutMillis: Long = 2000, origin: String = "unspecified"): Result =
        transact(0x0A, 0x0B, handle, byteArrayOf(), timeoutMillis, origin)

    fun write(handle: Int, value: ByteArray, timeoutMillis: Long = 2000,
              origin: String = "unspecified"): Result =
        transact(0x12, 0x13, handle, value.copyOf(), timeoutMillis, origin)

    private fun transact(opcode: Int, response: Int, handle: Int, value: ByteArray,
                         timeoutMillis: Long, origin: String): Result {
        require(handle in 0..0xFFFF)
        require(timeoutMillis > 0)
        return requestMutex.withLock {
            val p = Pending(ids.incrementAndGet(), opcode, response, handle, origin, System.nanoTime())
            val accepted = synchronized(monitor) {
                if (closed) false else { pending = p; true }
            }
            if (!accepted) {
                emit("reject-closed", opcode, handle, value.size, p)
                return@withLock Result(error = "closed")
            }
            val pdu = byteArrayOf(opcode.toByte(), handle.toByte(), (handle shr 8).toByte()) + value
            send(pdu, p, handle, origin)
            var timedOut = false
            try {
                synchronized(monitor) {
                    val deadline = p.started + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
                    while (p.result == null && !closed) {
                        val remaining = deadline - System.nanoTime()
                        if (remaining <= 0) { timedOut = true; break }
                        java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(monitor, remaining)
                    }
                    if (timedOut) p.result = Result(error = "timeout")
                    if (pending === p) pending = null
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                close("interrupted")
            }
            if (timedOut) close("timeout")
            val result = synchronized(monitor) { p.result ?: Result(error = "closed") }
            emit(if (result.success) "complete" else "failed", opcode, handle,
                result.value?.size ?: 0, p)
            result.copy(value = result.value?.copyOf())
        }
    }

    private fun send(pdu: ByteArray, p: Pending?, handle: Int?, origin: String): Boolean {
        return try {
            val written = sendMutex.withLock {
                if (closed) return@withLock false
                output.write(pdu)
                output.flush()
                true
            }
            if (written) emit("tx", pdu[0].toInt() and 255, handle,
                (pdu.size - if (pdu.size >= 3) 3 else 1).coerceAtLeast(0), p, origin = origin, pduLength = pdu.size)
            written
        } catch (e: Exception) {
            emit("tx-io-error", pdu[0].toInt() and 255, handle, pdu.size, p,
                origin = origin, pduLength = pdu.size, cause = e)
            close("output-io")
            false
        }
    }

    /** Never waits on reader, request or output locks. Closing the bearer interrupts its IO. */
    fun close(reason: String = "closed") {
        synchronized(monitor) {
            if (closed) return
            closed = true
            pending?.let { if (it.result == null) it.result = Result(error = reason) }
            monitor.notifyAll()
        }
        runCatching { closeBearer() }.onFailure { emit("close-io-error", cause = it) }
        emit("closed:$reason")
        runCatching { onClosed(reason) }
    }

    private fun readLoop() {
        val buffer = ByteArray(65535)
        try {
            while (!closed) {
                val n = input.read(buffer)
                if (n < 0) { close("eof"); return }
                if (closed) return
                if (n == 0) continue
                val data = buffer.copyOf(n)
                val opcode = data[0].toInt() and 255
                if (opcode == 0x1B || opcode == 0x1D) {
                    if (n < 3) { emit("invalid-length", opcode, length = n, pduLength = n); continue }
                    val handle = (data[1].toInt() and 255) or ((data[2].toInt() and 255) shl 8)
                    emit("rx-unsolicited", opcode, handle, n - 3, pduLength = n)
                    if (opcode == 0x1D && !send(byteArrayOf(0x1E), null, handle, "indication-ack")) return
                    if (!closed) runCatching { onValue(handle, data.copyOfRange(3, n)) }
                        .onFailure { emit("value-handler-error", opcode, handle, n - 3, pduLength = n, cause = it) }
                    continue
                }
                var correlated: Pending? = null
                synchronized(monitor) {
                    val p = pending
                    val correlatedError = opcode == 0x01 && n == 5 && p != null &&
                        (data[1].toInt() and 255) == p.opcode &&
                        ((data[2].toInt() and 255) or ((data[3].toInt() and 255) shl 8)) == p.handle
                    val matching = p != null && opcode == p.response &&
                        (opcode != 0x13 || n == 1)
                    if (p != null && p.result == null && (correlatedError || matching)) {
                        correlated = p
                        p.result = if (correlatedError) Result(error = "att-error:${data[4].toInt() and 255}")
                        else Result(value = data.copyOfRange(1, n))
                        monitor.notifyAll()
                    }
                }
                // Diagnostic callbacks must not hold the monitor used by close/waiters.
                emit(if (correlated != null) "rx" else "rx-unmatched", opcode,
                    if (opcode == 0x01 && n == 5) (data[2].toInt() and 255) or ((data[3].toInt() and 255) shl 8) else correlated?.handle,
                    (n - 1).coerceAtLeast(0), correlated,
                    if (opcode == 0x01 && n == 5) data[4].toInt() and 255 else null,
                    pduLength = n,
                    errorRequestOpcode = if (opcode == 0x01 && n == 5) data[1].toInt() and 255 else null)
            }
        } catch (e: Exception) {
            val p = synchronized(monitor) { pending }
            emit("rx-io-error", handle = p?.handle, p = p, cause = e)
            close("input-io")
        }
    }
}

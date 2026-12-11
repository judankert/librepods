package me.kavishdevar.librepods.bluetooth

import java.io.Closeable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/** Owns attempt/session generations so late work cannot tear down a replacement session. */
internal class ConnectionSessionGuard {
    private val ids = AtomicLong()
    private var inFlight: Long? = null
    private var active: Long? = null
    private var pendingSocket: Closeable? = null
    private var stopped = false

    @Synchronized fun beginAttempt(): Long? {
        if (stopped || inFlight != null) return null
        return ids.incrementAndGet().also { inFlight = it }
    }

    @Synchronized fun trackPendingSocket(attempt: Long, socket: Closeable): Boolean {
        if (stopped || inFlight != attempt) return false
        pendingSocket = socket
        return true
    }

    @Synchronized fun trackActiveSocket(generation: Long, socket: Closeable): Boolean {
        if (stopped || active != generation) return false
        pendingSocket = socket
        return true
    }

    @Synchronized fun clearPendingSocket(attempt: Long, socket: Closeable) {
        if ((inFlight == attempt || active == attempt) && pendingSocket === socket) pendingSocket = null
    }

    /** Prevents late blocking connects from publishing after service shutdown. */
    fun shutdown() {
        val socket: Closeable?
        synchronized(this) {
            stopped = true
            inFlight = null
            active = null
            socket = pendingSocket
            pendingSocket = null
        }
        try { socket?.close() } catch (_: Exception) { }
    }

    @Synchronized fun publish(attempt: Long): Boolean {
        if (stopped || inFlight != attempt) return false
        active = attempt
        inFlight = null
        pendingSocket = null
        return true
    }

    @Synchronized fun fail(attempt: Long): Boolean {
        if (inFlight != attempt) return false
        inFlight = null
        pendingSocket = null
        return true
    }

    @Synchronized fun isCurrent(generation: Long): Boolean = active == generation

    @Synchronized fun currentGeneration(): Long? = active

    fun invalidate(generation: Long): Boolean {
        val socket: Closeable?
        synchronized(this) {
            if (active != generation) return false
            active = null
            socket = pendingSocket
            pendingSocket = null
        }
        try { socket?.close() } catch (_: Exception) { }
        return true
    }
}

/** BluetoothSocket.connect() is blocking; timeout must close the socket, not just cancel a coroutine. */
internal object BlockingSocketConnect {
    fun connect(socket: Closeable, timeoutMillis: Long, connect: () -> Unit) {
        require(timeoutMillis > 0)
        val task = FutureTask(connect)
        Thread(task, "BluetoothSocket-connect").apply { isDaemon = true; start() }
        try {
            task.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            try { socket.close() } catch (_: Exception) { }
            task.cancel(true)
            throw e
        } catch (e: InterruptedException) {
            try { socket.close() } catch (_: Exception) { }
            task.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            if (cause is Exception) throw cause
            throw RuntimeException(cause)
        }
    }
}

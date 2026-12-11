/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.bluetooth

import android.bluetooth.BluetoothSocket
import android.util.Log
import me.kavishdevar.librepods.utils.AttDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

private const val TAG = "ATTManager"

enum class ATTHandles(val value: Int) {
    TRANSPARENCY(0x18),
    LOUD_SOUND_REDUCTION(0x1B),
    HEARING_AID(0x2A)
}

enum class ATTCCCDHandles(val value: Int) {
    TRANSPARENCY(ATTHandles.TRANSPARENCY.value + 1),
    // LOUD_SOUND_REDUCTION CCCD is not supported by the peer.
    HEARING_AID(ATTHandles.HEARING_AID.value + 1)
}

data class AttState(
    val generation: Long = 0,
    val connected: Boolean = false,
    val ready: Boolean = false,
    val characteristics: Map<ATTHandles, ByteArray> = emptyMap(),
    val error: String? = null
)

class ATTManagerv2 {
    private class Session(val generation: Long, val socket: BluetoothSocket) {
        lateinit var transport: AttTransport
        var initializationError: String? = null
        val hearing = HearingAidReadback()
    }
    private val lock = Any()
    private var generation = 0L
    private var current: Session? = null
    private val cache = mutableMapOf<ATTHandles, ByteArray>()
    private val mutableState = MutableStateFlow(AttState())
    val state: StateFlow<AttState> = mutableState.asStateFlow()
    val characteristicList: Map<ATTHandles, ByteArray>
        get() = synchronized(lock) { copiedCache() }
    @Volatile private var onNotificationReceived: ((Byte, ByteArray) -> Unit)? = null

    private fun copiedCache(): Map<ATTHandles, ByteArray> = cache.mapValues { it.value.copyOf() }
    private fun publishLocked(ready: Boolean = mutableState.value.ready, error: String? = current?.initializationError) {
        mutableState.value = AttState(generation, current != null, ready && current != null, copiedCache(), error)
    }
    private fun diagnostic(message: String) { AttDiagnostics.record(TAG, "[DEBUG-BTTRACE] ATT $message") }

    /** Connection failures before a reader exists must reach the settings UI as well. */
    fun reportSetupError(error: String) {
        synchronized(lock) { publishLocked(ready = false, error = error) }
        diagnostic("phase=setup-unavailable error=$error")
    }

    fun startReader(socket: BluetoothSocket? = BluetoothConnectionManager.attSocket) {
        val captured = socket ?: return
        val input = try { captured.inputStream } catch (e: Exception) {
            Log.e(TAG, "[DEBUG-BTTRACE] ATT phase=stream-acquisition-failed direction=rx", e)
            throw java.io.IOException("ATT input stream acquisition failed", e)
        }
        val output = try { captured.outputStream } catch (e: Exception) {
            Log.e(TAG, "[DEBUG-BTTRACE] ATT phase=stream-acquisition-failed direction=tx", e)
            throw java.io.IOException("ATT output stream acquisition failed", e)
        }
        val previous: Session?
        val session: Session
        synchronized(lock) {
            previous = current
            generation += 1
            session = Session(generation, captured)
            session.transport = AttTransport(session.generation, input, output,
                closeBearer = { captured.close() },
                onValue = { handle, value -> received(session, handle, value) },
                onClosed = { reason -> closed(session, reason) },
                trace = { e ->
                    val message = "sid=${e.sid} txid=${e.txid} opcode=${e.opcode?.let { "0x%02X".format(Locale.ROOT, it) }} handle=${e.handle?.let { "0x%04X".format(Locale.ROOT, it) }} length=${e.length} pduLength=${e.pduLength} monoNs=${e.timeNanos} durationNs=${e.durationNanos} origin=${e.origin} phase=${e.phase} errorCode=${e.errorCode} errorRequestOpcode=${e.errorRequestOpcode}"
                    if (e.cause == null) diagnostic(message)
                    else AttDiagnostics.record(TAG, "[DEBUG-BTTRACE] ATT $message", e.cause)
                })
            current = session
            cache.clear()
            publishLocked(ready = false)
        }
        previous?.transport?.close("replaced")
        diagnostic("sid=${session.generation} phase=start origin=startReader")
        session.transport.start()
    }

    private fun closed(session: Session, reason: String) {
        synchronized(lock) {
            if (current !== session) return
            current = null
            if (BluetoothConnectionManager.attSocket === session.socket) BluetoothConnectionManager.attSocket = null
            cache.clear()
            publishLocked(ready = false, error = reason)
        }
    }

    fun stopReader() { val s = synchronized(lock) { current }; if (s != null) invalidate(s, "stopped") }
    fun stopReader(socket: BluetoothSocket) {
        val s = synchronized(lock) { current?.takeIf { it.socket === socket } }
        if (s != null) invalidate(s, "stopped")
    }
    private fun invalidate(session: Session, reason: String) {
        closed(session, reason)
        session.transport.close(reason)
    }
    fun disconnected() { val s = synchronized(lock) { current }; if (s != null) invalidate(s, "disconnected") }

    fun setOnNotificationReceived(listener: ((handle: Byte, value: ByteArray) -> Unit)?) {
        onNotificationReceived = listener
    }

    private fun valid(handle: ATTHandles, value: ByteArray): Boolean =
        value.size >= when (handle) {
            ATTHandles.LOUD_SOUND_REDUCTION -> 1
            ATTHandles.TRANSPARENCY -> 100
            ATTHandles.HEARING_AID -> 104
        }

    private fun store(session: Session, handle: ATTHandles, value: ByteArray, origin: String): Boolean {
        if (!valid(handle, value)) {
            diagnostic("sid=${session.generation} handle=${handle.value} length=${value.size} origin=$origin phase=invalid-length")
            failed(session, "invalid-length:${handle.value}")
            return false
        }
        synchronized(lock) {
            if (current !== session || !session.transport.isOpen) return false
            cache[handle] = value.copyOf()
            publishLocked()
        }
        return true
    }
    private fun received(session: Session, handle: Int, value: ByteArray) {
        val known = ATTHandles.entries.firstOrNull { it.value == handle } ?: return
        if (store(session, known, value, "notification")) {
            runCatching { onNotificationReceived?.invoke(handle.toByte(), value.copyOf()) }
        }
    }
    private fun failed(session: Session, error: String) {
        synchronized(lock) {
            if (current === session) publishLocked(error = error)
        }
    }
    private fun capture(handle: Int, origin: String, expectedGeneration: Long?, requireReady: Boolean): Session? {
        return synchronized(lock) {
            current?.takeIf {
                it.transport.isOpen && (expectedGeneration == null || it.generation == expectedGeneration) &&
                    (!requireReady || mutableState.value.ready)
            }.also {
                if (it == null) diagnostic("sid=${current?.generation ?: generation} handle=$handle origin=$origin phase=reject-unavailable expectedGeneration=$expectedGeneration")
            }
        }
    }

    fun getCharacteristic(handle: ATTHandles, origin: String = "unspecified", expectedGeneration: Long? = null): ByteArray? {
        val s = capture(handle.value, origin, expectedGeneration, false) ?: return null
        synchronized(lock) {
            if (current === s) cache[handle]?.let { return it.copyOf() }
        }
        return readCaptured(s, handle, 2000, origin)
    }

    fun readCharacteristic(handle: ATTHandles, timeoutMillis: Long = 2000,
                           origin: String = "unspecified", expectedGeneration: Long? = null): ByteArray? {
        val s = capture(handle.value, origin, expectedGeneration, false) ?: return null
        return readCaptured(s, handle, timeoutMillis, origin)
    }

    private fun live(s: Session): Boolean = synchronized(lock) { current === s && s.transport.isOpen }

    private fun <T> ordered(s: Session, handle: ATTHandles, block: () -> T): T =
        if (handle == ATTHandles.HEARING_AID) s.hearing.ordered(block) else block()

    private fun readCaptured(s: Session, handle: ATTHandles, timeoutMillis: Long, origin: String): ByteArray? =
        ordered(s, handle) {
            if (!live(s)) return@ordered null
            val result = s.transport.read(handle.value, timeoutMillis, origin)
            if (!result.success) {
                if (handle != ATTHandles.HEARING_AID) failed(s, result.error ?: "read-failed")
                return@ordered null
            }
            val value = result.value ?: return@ordered null
            // Hearing operation errors are returned to the caller, not global readiness errors.
            if (handle == ATTHandles.HEARING_AID && !valid(handle, value)) return@ordered null
            if (store(s, handle, value, origin)) value.copyOf() else null
        }

    /** ACK is not confirmation: read back on the exact captured bearer under its hearing lock. */
    fun writeHearingAidWithReadback(data: ByteArray, expectedGeneration: Long): HearingAidReadbackResult {
        val s = capture(ATTHandles.HEARING_AID.value, "hearing-write-readback", expectedGeneration, true)
            ?: return HearingAidReadbackResult(HearingAidReadbackOutcome.SESSION_UNAVAILABLE,
                "Hearing settings session is not ready or has changed")
        return writeHearingAidCaptured(s, data, 2000, "hearing-write-readback")
    }

    private fun writeHearingAidCaptured(s: Session, data: ByteArray, timeoutMillis: Long,
                                       origin: String): HearingAidReadbackResult =
        s.hearing.writeWithReadback(data,
            isLive = { live(s) },
            write = { s.transport.write(ATTHandles.HEARING_AID.value, it, timeoutMillis, origin) },
            read = { s.transport.read(ATTHandles.HEARING_AID.value, timeoutMillis, "$origin-readback") },
            store = { store(s, ATTHandles.HEARING_AID, it, "$origin-readback") })

    fun writeCharacteristic(handle: ATTHandles, data: ByteArray, timeoutMillis: Long = 2000,
                            origin: String = "unspecified", expectedGeneration: Long? = null): Boolean {
        val value = data.copyOf()
        val s = capture(handle.value, origin, expectedGeneration, true) ?: return false
        if (handle == ATTHandles.HEARING_AID) {
            return writeHearingAidCaptured(s, value, timeoutMillis, origin).outcome == HearingAidReadbackOutcome.CONFIRMED
        }
        if (!valid(handle, value)) {
            diagnostic("sid=${s.generation} handle=${handle.value} length=${value.size} origin=$origin phase=write-rejected-invalid-length")
            failed(s, "invalid-length:${handle.value}")
            return false
        }
        val result = s.transport.write(handle.value, value, timeoutMillis, origin)
        if (!result.success) { failed(s, result.error ?: "write-failed"); return false }
        return store(s, handle, value, origin)
    }

    fun writeCharacteristic(handle: Byte, data: ByteArray, timeoutMillis: Long = 2000,
                            origin: String = "unspecified", expectedGeneration: Long? = null): Boolean {
        val fullHandle = handle.toInt() and 255
        val known = ATTHandles.entries.firstOrNull { it.value == fullHandle }
        if (known != null) return writeCharacteristic(known, data, timeoutMillis, origin, expectedGeneration)
        val s = capture(fullHandle, origin, expectedGeneration, true) ?: return false
        val result = s.transport.write(fullHandle, data.copyOf(), timeoutMillis, origin)
        if (!result.success) failed(s, result.error ?: "write-failed")
        return result.success && synchronized(lock) { current === s && s.transport.isOpen }
    }

    fun enableNotification(handle: ATTCCCDHandles) {
        val s = capture(handle.value, "enableNotification", null, true) ?: return
        enableNotification(s, handle, "enableNotification")
    }
    private fun enableNotification(s: Session, handle: ATTCCCDHandles, origin: String): Boolean {
        val result = s.transport.write(handle.value, byteArrayOf(0x01, 0x00), origin = origin)
        if (!result.success) failed(s, result.error ?: "cccd-failed")
        return result.success && synchronized(lock) { current === s && s.transport.isOpen }
    }

    fun initializeSession(socket: BluetoothSocket, origin: String = "service-init"): Boolean {
        if (synchronized(lock) { current?.socket !== socket }) startReader(socket)
        val s = synchronized(lock) { current?.takeIf { it.socket === socket } } ?: return false
        synchronized(lock) {
            if (current !== s) return false
            s.initializationError = null
            publishLocked(ready = false)
        }
        val failures = mutableListOf<String>()
        val completed = mutableListOf<Int>()
        fun recordFailure(error: String) {
            failures += error
            synchronized(lock) {
                if (current === s) {
                    s.initializationError = failures.joinToString(";")
                    publishLocked(ready = false)
                }
            }
        }
        // Every operation targets this exact captured bearer, never a subsequently global socket.
        for (handle in listOf(ATTHandles.LOUD_SOUND_REDUCTION, ATTHandles.TRANSPARENCY, ATTHandles.HEARING_AID)) {
            ordered(s, handle) {
                if (!live(s)) {
                    recordFailure("read:${handle.value}:session-replaced")
                    return@ordered
                }
                val result = s.transport.read(handle.value, origin = origin)
                val value = result.value
                val error = when {
                    !result.success -> result.error ?: "read-failed"
                    value == null || !valid(handle, value) -> "invalid-length:${handle.value}"
                    !store(s, handle, value, origin) -> "session-replaced"
                    else -> null
                }
                if (error == null) completed += handle.value else {
                    recordFailure("read:${handle.value}:$error")
                    diagnostic("sid=${s.generation} handle=${handle.value} length=${value?.size ?: 0} origin=$origin phase=init-read-failed error=$error")
                }
            }
        }
        for (handle in listOf(ATTCCCDHandles.TRANSPARENCY, ATTCCCDHandles.HEARING_AID)) {
            val result = s.transport.write(handle.value, byteArrayOf(0x01, 0x00), origin = origin)
            if (result.success) completed += handle.value else {
                val error = result.error ?: "cccd-failed"
                recordFailure("cccd:${handle.value}:$error")
                diagnostic("sid=${s.generation} handle=${handle.value} origin=$origin phase=init-cccd-failed error=$error")
            }
        }
        val live = synchronized(lock) {
            if (current !== s || !s.transport.isOpen) false else {
                // Ready means all initial attempts finished on a live captured session.
                // Presence and parser validation gate each individual UI control.
                publishLocked(ready = true, error = failures.takeIf { it.isNotEmpty() }?.joinToString(";"))
                true
            }
        }
        diagnostic("sid=${s.generation} origin=$origin phase=init-summary attempted=5 succeeded=${completed.size} handles=$completed ready=$live errors=$failures")
        return live
    }
}

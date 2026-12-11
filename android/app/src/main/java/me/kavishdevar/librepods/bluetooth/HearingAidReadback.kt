package me.kavishdevar.librepods.bluetooth

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class HearingAidReadbackOutcome {
    CONFIRMED, ACK_FAILED, READBACK_FAILED, MISMATCH, SESSION_UNAVAILABLE, INVALID_PAYLOAD
}

data class HearingAidReadbackResult(val outcome: HearingAidReadbackOutcome, val message: String)

/** Pure, per-bearer ordering. Keep transport's request serialization underneath this lock.
 * Never take this lock on the ATT reader/notification thread: a request may be awaiting it.
 */
internal class HearingAidReadback {
    private val lock = ReentrantLock()

    fun <T> ordered(block: () -> T): T = lock.withLock(block)

    fun writeWithReadback(
        data: ByteArray,
        isLive: () -> Boolean,
        write: (ByteArray) -> AttTransport.Result,
        read: () -> AttTransport.Result,
        store: (ByteArray) -> Boolean
    ): HearingAidReadbackResult {
        // Copy before waiting for ordering, so a caller cannot mutate the queued payload.
        val submitted = data.copyOf()
        return ordered {
            when {
                !isLive() -> HearingAidReadbackResult(HearingAidReadbackOutcome.SESSION_UNAVAILABLE,
                    "Hearing settings session is no longer available")
                submitted.size < 104 -> HearingAidReadbackResult(HearingAidReadbackOutcome.INVALID_PAYLOAD,
                    "Hearing settings require at least 104 bytes")
                else -> {
                    val ack = write(submitted)
                    if (!ack.success) {
                        HearingAidReadbackResult(HearingAidReadbackOutcome.ACK_FAILED,
                            "Hearing settings write was not acknowledged: ${ack.error}")
                    } else if (!isLive()) {
                        HearingAidReadbackResult(HearingAidReadbackOutcome.READBACK_FAILED,
                            "Write acknowledged, but the hearing settings session changed before readback")
                    } else {
                        val result = read()
                        val actual = result.value
                        if (!result.success || actual == null || actual.size < 104) {
                            HearingAidReadbackResult(HearingAidReadbackOutcome.READBACK_FAILED,
                                "Write acknowledged, but fresh readback failed: ${result.error ?: "invalid-length"}")
                        } else if (!isLive() || !store(actual.copyOf())) {
                            HearingAidReadbackResult(HearingAidReadbackOutcome.READBACK_FAILED,
                                "Write acknowledged, but the hearing settings session changed during readback")
                        // The four-byte envelope differs between set and read packets
                        // (encoder sets byte 2 to 0x64). Compare the editable DSP fields,
                        // not transport metadata or unedited firmware extension bytes.
                        } else if (!(4 until 104).all { submitted[it] == actual[it] }) {
                            HearingAidReadbackResult(HearingAidReadbackOutcome.MISMATCH,
                                "Write acknowledged, but AirPods returned different hearing settings")
                        } else {
                            HearingAidReadbackResult(HearingAidReadbackOutcome.CONFIRMED,
                                "Hearing settings confirmed by fresh readback")
                        }
                    }
                }
            }
        }
    }
}

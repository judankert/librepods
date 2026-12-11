package me.kavishdevar.librepods.data

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HearingSettingsPayloadTest {
    private fun hearing() = HearingAidSettings(
        leftEQ = FloatArray(8) { it.toFloat() },
        rightEQ = FloatArray(8) { (it + 8).toFloat() },
        leftAmplification = 0.2f, rightAmplification = 0.4f,
        leftTone = 0.1f, rightTone = -0.1f,
        leftConversationBoost = true, rightConversationBoost = false,
        leftAmbientNoiseReduction = 0.3f, rightAmbientNoiseReduction = 0.5f,
        netAmplification = 0.3f, balance = 0.2f, ownVoiceAmplification = 0.6f
    )

    private fun transparency(ownVoice: Float? = null) = TransparencySettings(
        enabled = true, leftEQ = FloatArray(8), rightEQ = FloatArray(8),
        leftAmplification = 0.2f, rightAmplification = 0.4f,
        leftTone = 0.1f, rightTone = -0.1f,
        leftConversationBoost = true, rightConversationBoost = false,
        leftAmbientNoiseReduction = 0.3f, rightAmbientNoiseReduction = 0.5f,
        netAmplification = 0.3f, balance = 0.2f, ownVoiceAmplification = ownVoice
    )

    @Test fun hearingEncodingDoesNotMutateConfirmedDataAndPreservesTrailingBytes() {
        val confirmed = ByteArray(108) { it.toByte() }
        val before = confirmed.copyOf()
        val encoded = encodeHearingAidSettings(confirmed, hearing())!!
        assertArrayEquals(before, confirmed)
        assertNotSame(confirmed, encoded)
        assertEquals(0x64.toByte(), encoded[2])
        assertArrayEquals(before.copyOfRange(104, 108), encoded.copyOfRange(104, 108))
        val parsed = parseHearingAidSettingsResponse(encoded)!!
        assertArrayEquals(hearing().leftEQ, parsed.leftEQ, 0f)
        assertArrayEquals(hearing().rightEQ, parsed.rightEQ, 0f)
        assertEquals(0.2f, parsed.leftAmplification, 0f)
        assertEquals(0.4f, parsed.rightAmplification, 0f)
        assertEquals(0.6f, parsed.ownVoiceAmplification, 0f)
        assertTrue(parsed.leftConversationBoost)
        assertFalse(parsed.rightConversationBoost)
    }

    @Test fun shortHearingDataAndInvalidEqCannotBeSent() {
        var sends = 0
        sendHearingAidSettings(ByteArray(103), hearing()) { _, _ -> sends++ }
        assertEquals(0, sends)
        assertNull(encodeHearingAidSettings(ByteArray(104), hearing().copy(leftEQ = FloatArray(7))))
        assertNull(encodeHearingAidSettings(ByteArray(104), hearing().copy(rightEQ = FloatArray(9))))
    }

    @Test fun sendingHearingDataKeepsOriginalCacheUntouched() {
        val data = ByteArray(104)
        val before = data.copyOf()
        var sent: ByteArray? = null
        sendHearingAidSettings(data, hearing()) { _, payload -> sent = payload }
        assertNotNull(sent)
        assertArrayEquals(before, data)
    }

    @Test fun truncatedTransparencyDataIsRejectedWithoutBufferUnderflow() {
        for (length in 0..99) assertNull(parseTransparencySettingsResponse(ByteArray(length)))
        assertNotNull(parseTransparencySettingsResponse(ByteArray(100)))
        assertNotNull(parseTransparencySettingsResponse(ByteArray(103)))
    }

    @Test fun transparencyEncodingRetainsOptionalOwnVoiceField() {
        val encoded = encodeTransparencySettings(transparency(0.6f))!!
        assertEquals(104, encoded.size)
        assertEquals(0.6f, ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN).getFloat(100), 0f)
        assertEquals(0.6f, parseTransparencySettingsResponse(encoded)!!.ownVoiceAmplification!!, 0f)
    }

    @Test fun transparencyWithoutOptionalOwnVoiceRetainsOriginalLayout() {
        val encoded = encodeTransparencySettings(transparency())!!
        assertEquals(100, encoded.size)
        val parsed = parseTransparencySettingsResponse(encoded)!!
        assertNull(parsed.ownVoiceAmplification)
        assertEquals(0.2f, parsed.leftAmplification, 0f)
        assertEquals(0.4f, parsed.rightAmplification, 0f)
        assertTrue(parsed.enabled)
    }

    @Test fun invalidTransparencyEqCannotBeSent() {
        var sends = 0
        sendTransparencySettings({ _, _ -> sends++ }, transparency().copy(leftEQ = FloatArray(7)))
        assertEquals(0, sends)
        assertNull(encodeTransparencySettings(transparency().copy(rightEQ = FloatArray(9))))
    }
}

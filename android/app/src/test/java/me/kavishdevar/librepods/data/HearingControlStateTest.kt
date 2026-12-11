package me.kavishdevar.librepods.data

import org.junit.Assert.*
import org.junit.Test

class HearingControlStateTest {
    @Test fun absentTruncatedAndInvalidStateIsNotOff() {
        assertNull(peerEnabled(null))
        assertNull(peerEnabled(byteArrayOf()))
        assertNull(peerEnabled(byteArrayOf(0)))
        assertNull(peerEnabled(byteArrayOf(1), 1))
        assertNull(hearingAidEnabled(byteArrayOf(1), byteArrayOf(1)))
        assertNull(hearingAidEnabled(byteArrayOf(1, 1), null))
    }

    @Test fun decodesOnAndOffFromPeer() {
        assertEquals(true, peerEnabled(byteArrayOf(1)))
        assertEquals(false, peerEnabled(byteArrayOf(2)))
        assertEquals(true, hearingAidEnabled(byteArrayOf(1, 1), byteArrayOf(1)))
        assertEquals(false, hearingAidEnabled(byteArrayOf(1, 2), byteArrayOf(1)))
        assertEquals(false, hearingAidEnabled(byteArrayOf(1, 1), byteArrayOf(2)))
    }

    @Test fun initialUnknownReconnectAndLateNotificationsProduceLiveState() {
        var aid: ByteArray? = null
        var assist: ByteArray? = null
        assertNull(hearingAidEnabled(aid, assist))
        aid = byteArrayOf(1, 1)
        assertNull(hearingAidEnabled(aid, assist))
        assist = byteArrayOf(1)
        assertEquals(true, hearingAidEnabled(aid, assist))
        aid = null
        assist = null
        assertNull(hearingAidEnabled(aid, assist))
        assist = byteArrayOf(1)
        aid = byteArrayOf(1, 2)
        assertEquals(false, hearingAidEnabled(aid, assist))
    }
}

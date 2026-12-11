package me.kavishdevar.librepods.data

import org.junit.Assert.*
import org.junit.Test

class AttSettingsEditTest {
    @Test fun loadedDeviceSettingsHaveNoUserEditAndCannotSend() {
        val edit: AttSettingsEdit? = null
        assertFalse(edit?.canSend(1, ready = true, initialized = true) == true)
    }

    @Test fun aCurrentExplicitUserEditCanSendAfterInitialization() {
        assertTrue(AttSettingsEdit(1, 1).canSend(1, ready = true, initialized = true))
    }

    @Test fun disconnectedBearerCannotSend() {
        assertFalse(AttSettingsEdit(1, 1).canSend(1, ready = false, initialized = true))
    }

    @Test fun anEditCannotSendAgainstUnloadedSettings() {
        assertFalse(AttSettingsEdit(1, 1).canSend(1, ready = true, initialized = false))
    }

    @Test fun delayedOldEditCannotLandOnReplacementSession() {
        assertFalse(AttSettingsEdit(1, 1).canSend(2, ready = true, initialized = true))
    }

    @Test fun distinctUserRevisionsRestartTheScopedDebounce() {
        assertNotEquals(AttSettingsEdit(1, 1), AttSettingsEdit(1, 2))
        assertEquals(AttSettingsEdit(1, 1), AttSettingsEdit(1, 1))
    }
}

package me.kavishdevar.librepods.data

/** An explicit UI edit, never constructed by device-state synchronization. */
data class AttSettingsEdit(val generation: Long, val revision: Int) {
    fun canSend(currentGeneration: Long, ready: Boolean, initialized: Boolean): Boolean =
        generation == currentGeneration && ready && initialized
}

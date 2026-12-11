package me.kavishdevar.librepods.data

/** Gate read-modify-write edits until the peer confirms the full mask, or the caller times out. */
internal class ListeningModeSelection {
    private var expected: Int? = null
    private var sequence = 0L

    @Synchronized
    fun request(confirmed: Int?, bit: Int): Pair<Long, Int>? {
        if (expected != null || confirmed == null || bit !in listOf(1, 2, 4, 8)) return null
        val next = confirmed xor bit
        if (Integer.bitCount(next and 0x0F) < 2) return null
        expected = next
        return ++sequence to next
    }

    @Synchronized
    fun confirm(value: Int): Boolean {
        if (expected != value) return false
        expected = null
        return true
    }

    @Synchronized
    fun expire(token: Long): Boolean {
        if (token != sequence || expected == null) return false
        expected = null
        return true
    }

    @Synchronized
    fun reset() {
        expected = null
        sequence++
    }
}

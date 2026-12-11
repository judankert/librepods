package me.kavishdevar.librepods.data

/** Missing, truncated and unrecognized peer values are unknown, not disabled. */
fun peerEnabled(value: ByteArray?, index: Int = 0): Boolean? = when (value?.getOrNull(index)) {
    0x01.toByte() -> true
    0x02.toByte() -> false
    else -> null
}

fun hearingAidEnabled(aid: ByteArray?, assist: ByteArray?): Boolean? {
    val aidEnabled = peerEnabled(aid, 1) ?: return null
    val assistEnabled = peerEnabled(assist) ?: return null
    return aidEnabled && assistEnabled
}

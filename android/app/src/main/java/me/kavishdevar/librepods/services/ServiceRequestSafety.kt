package me.kavishdevar.librepods.services

/** No local intent is ever promoted to peer-confirmed ownership. */
class HeadTrackingRequestGate {
    data class Token(val connection: Long, val request: Long)
    private var sequence = 0L
    private var active: Token? = null
    private var takeover = false
    private var followUp = false

    @Synchronized fun begin(connection: Long): Token? {
        if (active?.connection == connection) return null
        return Token(connection, ++sequence).also {
            active = it
            takeover = false
            followUp = false
        }
    }
    @Synchronized fun isCurrent(token: Token, connection: Long?): Boolean =
        active == token && token.connection == connection
    @Synchronized fun claimTakeover(token: Token, ownership: Int?): Boolean {
        if (active != token || takeover || ownership == null || ownership == 1) return false
        takeover = true
        return true
    }
    @Synchronized fun claimFollowUp(token: Token): Boolean {
        if (active != token || !takeover || followUp) return false
        followUp = true
        return true
    }
    @Synchronized fun revision(): Long = sequence
    @Synchronized fun currentToken(): Token? = active
    @Synchronized fun cancel() { active = null; ++sequence }
}

/** Compare rendered content, not every packet or mutable battery object. */
class NotificationContentGate {
    private var key: List<String?>? = null
    @Synchronized fun changed(title: String?, text: String?, reconnect: Boolean): Boolean {
        val next = listOf(title, text, reconnect.toString())
        if (key == next) return false
        key = next
        return true
    }
    @Synchronized fun clear() { key = null }
}

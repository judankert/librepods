package me.kavishdevar.librepods.services

/** Single-flight proxy acquisition, scoped to one profile, primary session and captured peer.
 * Completion/expiry releases only that revision; an opposite intent supersedes it immediately.
 * Synchronize on this gate around platform mutations as well as begin/reset to serialize intent.
 */
internal class AudioProfileRequestGate<D> {
    enum class Intent { CONNECT, DISCONNECT }
    enum class State { DISCONNECTED, CONNECTING, CONNECTED, DISCONNECTING }
    data class Token<D>(val profile: Int, val generation: Long, val device: D,
                        val intent: Intent, val revision: Long)

    private var sequence = 0L
    private var stopped = false
    private val pending = mutableMapOf<Int, Token<D>>()

    @Synchronized fun begin(profile: Int, generation: Long, device: D, intent: Intent): Token<D>? {
        if (stopped) return null
        val old = pending[profile]
        if (old?.generation == generation && old.device == device && old.intent == intent) return null
        return Token(profile, generation, device, intent, ++sequence).also { pending[profile] = it }
    }

    @Synchronized fun isCurrent(token: Token<D>, generation: Long?, device: D?): Boolean =
        !stopped && pending[token.profile] == token && token.generation == generation && token.device == device

    @Synchronized fun release(token: Token<D>): Boolean {
        if (pending[token.profile] != token) return false
        pending.remove(token.profile)
        return true
    }

    /** A timeout must not release a replacement token. */
    @Synchronized fun expire(token: Token<D>): Boolean = release(token)

    @Synchronized fun reset() { pending.clear() }
    @Synchronized fun shutdown() { stopped = true; pending.clear() }

    companion object {
        /** Do not rewrite policy or call connect/disconnect while already at the desired state. */
        fun needsMutation(intent: Intent, state: State): Boolean = when (intent) {
            Intent.CONNECT -> state != State.CONNECTED && state != State.CONNECTING
            Intent.DISCONNECT -> state != State.DISCONNECTED && state != State.DISCONNECTING
        }

        /** Close even for stale requests, denied permissions, or reflective/platform failures. */
        fun <T> withProxyCleanup(close: () -> Unit, action: () -> T): T = try {
            action()
        } finally {
            close()
        }
    }
}

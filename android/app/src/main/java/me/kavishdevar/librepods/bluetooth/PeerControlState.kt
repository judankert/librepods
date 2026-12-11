package me.kavishdevar.librepods.bluetooth

/** Peer-confirmed values and observers have different lifetimes: reconnect resets only values. */
internal class PeerControlState<K, L>(
    private val replayNotify: ((K, L, ByteArray?) -> Unit)? = null,
    private val notify: (K, L, ByteArray?) -> Unit
) {
    private val values = mutableMapOf<K, ByteArray>()
    private val observers = mutableMapOf<K, MutableSet<L>>()

    // Serialize replay, reset and delivery as well as storage, so an old replay cannot win a race.
    @Synchronized
    fun receive(key: K, value: ByteArray) {
        val copy = value.copyOf()
        values[key] = copy
        observers[key]?.toList()?.forEach { notify(key, it, copy.copyOf()) }
    }

    @Synchronized
    fun register(key: K, listener: L) {
        if (observers.getOrPut(key) { mutableSetOf() }.add(listener)) {
            (replayNotify ?: notify)(key, listener, values[key]?.copyOf())
        }
    }

    @Synchronized
    fun remove(key: K, listener: L) {
        observers[key]?.let {
            it.remove(listener)
            if (it.isEmpty()) observers.remove(key)
        }
    }

    @Synchronized
    fun reset() {
        values.clear()
        observers.toMap().forEach { (key, listeners) ->
            listeners.toList().forEach { notify(key, it, null) }
        }
    }

    @Synchronized
    fun get(key: K): ByteArray? = values[key]?.copyOf()

    @Synchronized
    fun snapshot(): Map<K, ByteArray> = values.mapValues { it.value.copyOf() }
}

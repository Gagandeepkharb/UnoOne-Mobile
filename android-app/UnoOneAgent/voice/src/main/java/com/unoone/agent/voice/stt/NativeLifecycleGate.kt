package com.unoone.agent.voice.stt

/**
 * Owns a native resource without holding the state monitor across JNI. Invalidate is Main-safe;
 * initialize/use/close may block in native code and MUST run on a worker. A canceled constructor
 * cannot publish after invalidation: its local candidate is disposed before initialize returns.
 * A new service owns a new gate, so old cleanup can never close its replacement's resource.
 */
internal class NativeLifecycleGate<T : Any>(private val onUncertain: (T) -> Unit = {}, private val dispose: (T) -> Boolean) {
    private val state = Any()
    private val operations = Any()
    private var generation = 0L
    private var closed = false
    private var resource: T? = null
    private var uncertain: T? = null
    private val closeLatch = NativeCloseLatch()
    fun isQuarantined(): Boolean = synchronized(state) { uncertain != null }
    private fun disposeChecked(old: T): Boolean {
        val ack = closeLatch.close { dispose(old) }
        if (!ack) {
            synchronized(state) { uncertain = old; closed = true; generation++ }
            onUncertain(old)
        }
        return ack
    }

    fun isOpen(): Boolean = synchronized(state) { !closed }
    fun hasResource(): Boolean = synchronized(state) { !closed && resource != null }

    fun initialize(factory: () -> T?): Boolean = synchronized(operations) {
        val ticket = synchronized(state) {
            if (closed) return false
            if (resource != null) return true
            generation
        }
        val candidate = factory() ?: return false
        val published = synchronized(state) {
            if (closed || generation != ticket) false
            else { resource = candidate; true }
        }
        if (!published) disposeChecked(candidate)
        published
    }

    fun <R> use(block: (T) -> R): R? = synchronized(operations) {
        val current = synchronized(state) { if (closed) null else resource } ?: return null
        block(current)
    }

    /** Never waits for a constructor or decode. */
    fun invalidate() = synchronized(state) {
        if (!closed) { closed = true; generation++ }
    }

    /** Worker-only: waits for native acknowledgement before disposing, exactly once. */
    fun close(): Boolean {
        invalidate()
        synchronized(operations) {
            if (isQuarantined()) return false
            val old = synchronized(state) { resource }
            if (old != null && !disposeChecked(old)) return false
            synchronized(state) { resource = null }
            return true
        }
    }
}

package com.unoone.agent.core.model

import java.io.Closeable

/** Process-wide, non-thread/non-Job-owned filesystem capabilities. Busy writers FAIL rather
 * than waiting behind a resident native mapping. All legitimate model payload writers must
 * acquire a Write token, including uninstall/prune/installation; raw same-UID/RCE is out of scope.
 * A read token outlives coroutine cancellation and is released only on native close ACK (or a
 * pre-allocation failure). Do not confuse this with the scheduling / allocation mutexes. */
object ModelArtifactLeases {
    private class State(var readers: Int = 0, var writer: Write? = null)
    private val states = mutableMapOf<String, State>()
    class Read internal constructor(val modelId: String) : Closeable {
        private var closed = false
        override fun close() = synchronized(states) {
            if (!closed) { closed = true; check(states.getValue(modelId).readers > 0); states.getValue(modelId).readers-- }
        }
    }
    class Write internal constructor(val modelId: String) : Closeable {
        private var closed = false
        fun checkFor(id: String) = synchronized(states) {
            check(!closed && id == modelId && states[id]?.writer === this) { "Invalid model writer capability" }
        }
        override fun close() = synchronized(states) {
            if (!closed) { check(states[modelId]?.writer === this); closed = true; states.getValue(modelId).writer = null }
        }
    }
    fun read(id: String): Read = synchronized(states) {
        val state = states.getOrPut(id) { State() }
        check(state.writer == null) { "Model files are being modified; retry after installation/removal" }
        state.readers++; Read(id)
    }
    fun write(id: String): Write = synchronized(states) {
        val state = states.getOrPut(id) { State() }
        check(state.writer == null && state.readers == 0) { "Model files retained by verification/native runtime/rollback; unload first (quarantine requires restart)" }
        Write(id).also { state.writer = it }
    }
    fun <T> writing(id: String, existing: Write? = null, block: (Write) -> T): T {
        if (existing != null) { existing.checkFor(id); return block(existing) }
        return write(id).use(block)
    }
}

/** Hash-verified open file (LFM) or locked, fully verified SDK path inventory (other runtimes).
 * SDKs retain their real filenames, NOT /proc fd paths. The read lock excludes all cooperating
 * writers for their whole mapped lifetime; only LFM uses descriptor-bound native opens.
 * Retain before transferring ownership. Closing one reference cannot release another's lease. */
class VerifiedModelAsset(
    val path: String, val spec: BrainModelSpec, val decoderFd: Int?,
    private val resources: Closeable
) : Closeable {
    private var references = 1
    @Synchronized fun retain(): VerifiedModelAsset { check(references > 0); references++; return this }
    @Synchronized fun checkFor(path: String, spec: BrainModelSpec) {
        check(references > 0 && this.path == path && this.spec == spec) { "Verified model capability mismatch/closed" }
    }
    @Synchronized override fun close() { check(references > 0); if (--references == 0) resources.close() }
}

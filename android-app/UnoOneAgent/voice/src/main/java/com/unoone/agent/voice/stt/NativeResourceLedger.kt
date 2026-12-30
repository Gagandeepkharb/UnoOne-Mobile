package com.unoone.agent.voice.stt

/** Own BEFORE any later JNI operation that can throw. A failed disposal stays strongly held;
 * successful disposal removes the reference. An uncertain pointer is never retried. */
internal class NativeResourceLedger(private val onUncertain: () -> Unit) {
    private class Entry(val release: () -> Unit, val latch: NativeCloseLatch = NativeCloseLatch())
    private val resources = java.util.IdentityHashMap<Any, Entry>()
    private var uncertain = false
    @Synchronized fun <T : Any> own(value: T, release: (T) -> Unit): T {
        check(!uncertain) { "Native ownership quarantined" }
        check(!resources.containsKey(value))
        resources[value] = Entry({ release(value) })
        return value
    }
    @Synchronized fun close(value: Any): Boolean {
        val entry = resources[value] ?: return true
        val ack = entry.latch.close { entry.release(); true }
        if (ack) resources.remove(value)
        else { uncertain = true; onUncertain() }
        return ack
    }
    @Synchronized fun isUncertain(): Boolean = uncertain
    @Synchronized fun retainedCount(): Int = resources.size
}

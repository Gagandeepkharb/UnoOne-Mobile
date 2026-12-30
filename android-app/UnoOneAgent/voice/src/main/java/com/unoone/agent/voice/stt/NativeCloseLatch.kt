package com.unoone.agent.voice.stt

/** A native release that throws may already have freed its pointer. Retrying is not recovery.
 * This seam is used for each KWS stream AND the engine/gate aggregate. */
internal class NativeCloseLatch {
    private var attempted = false
    private var acknowledged = false
    @Synchronized fun close(action: () -> Boolean): Boolean {
        if (attempted) return acknowledged
        attempted = true // latch BEFORE entering JNI
        acknowledged = try { action() } catch (_: Throwable) { false }
        return acknowledged
    }
}

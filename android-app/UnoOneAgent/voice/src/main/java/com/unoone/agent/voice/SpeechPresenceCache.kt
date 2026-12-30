package com.unoone.agent.voice

/** Setup hint only. Engine admission always verifies the actual files independently. */
internal class SpeechPresenceCache(private val now: () -> Long = android.os.SystemClock::elapsedRealtime) {
    private var checkedAt = -60_000L
    private var revision = -1L
    private var present = false

    @Synchronized fun read(inventoryRevision: Long, probe: () -> Boolean): Boolean {
        if (revision != inventoryRevision || now() - checkedAt >= 60_000L) {
            present = probe()
            checkedAt = now()
            revision = inventoryRevision
        }
        return present
    }
}

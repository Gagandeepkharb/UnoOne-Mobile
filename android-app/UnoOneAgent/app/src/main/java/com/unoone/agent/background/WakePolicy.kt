package com.unoone.agent.background

/** No Android objects: these decisions are also exercised on the host JVM. */
internal object WakePolicy {
    enum class Signal { KEEP, FOLLOW, COALESCED }
    fun signal(running: Boolean, queued: Boolean): Signal = when {
        queued -> Signal.COALESCED
        running -> Signal.FOLLOW // KEEP would lose a wake between a worker's last SELECT and return.
        else -> Signal.KEEP
    }

    enum class Alarm { EXACT, INEXACT }
    /** Return only what Android accepted, not what the permission probe suggested. */
    fun register(allowed: Boolean, exact: () -> Unit, inexact: () -> Unit): Alarm {
        if (allowed) {
            try {
                exact()
                return Alarm.EXACT
            } catch (_: SecurityException) {
                // Access changed between probe and registration. Fall through once.
            }
        }
        inexact() // failure must reach the caller; never report a successful registration
        return Alarm.INEXACT
    }

    /** An old IN_FLIGHT slot must not hide an earlier, claimable pending task. */
    fun nextTask(now: Long, earliest: Long?, claimable: Boolean, nextPending: Long?, retryMs: Long): Long? = when {
        earliest == null || earliest > now -> earliest
        claimable -> now
        else -> minOf(now + retryMs, nextPending?.takeIf { it > now } ?: Long.MAX_VALUE)
    }
}

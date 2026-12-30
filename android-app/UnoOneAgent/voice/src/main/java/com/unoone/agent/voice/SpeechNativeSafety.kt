package com.unoone.agent.voice

/** Native destruction and durable routing are distinct uncertainties, but BOTH revoke all
 * speech admission. Only process restart clears either latch; Stop/re-enable cannot renew it. */
internal class SpeechSafetyState {
    private val uncertain = java.util.IdentityHashMap<Any, Boolean>()
    private val residents = java.util.IdentityHashMap<Any, Long>()
    private var routingUncertain = false
    @Synchronized fun quarantine(resource: Any) { uncertain[resource] = true }
    @Synchronized fun quarantineRouting() { routingUncertain = true }
    @Synchronized fun isSafe(): Boolean = !routingUncertain && uncertain.isEmpty()
    @Synchronized fun requireSafe() { check(isSafe()) { "Speech native close or routing publication uncertain; restart required" } }
    @Synchronized fun residentBytes(): Long = residents.values.fold(0L, Math::addExact)
    @Synchronized fun adopt(resource: Any, estimate: Long) { requireSafe(); require(estimate > 0); residents[resource] = estimate }
    @Synchronized fun closed(resource: Any, acknowledged: Boolean) {
        if (acknowledged) residents.remove(resource) else uncertain[resource] = true
    }
}

internal object SpeechNativeSafety {
    private val state = SpeechSafetyState()
    fun quarantine(resource: Any) = state.quarantine(resource)
    fun quarantineRouting() = state.quarantineRouting()
    fun isSafe(): Boolean = state.isSafe()
    fun requireSafe() = state.requireSafe()
    fun residentBytes(): Long = state.residentBytes()
    fun adopt(resource: Any, estimate: Long) = state.adopt(resource, estimate)
    fun closed(resource: Any, acknowledged: Boolean) = state.closed(resource, acknowledged)
}

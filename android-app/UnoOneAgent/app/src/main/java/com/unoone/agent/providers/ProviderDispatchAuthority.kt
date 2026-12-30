package com.unoone.agent.providers

import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** Native, non-serialized authority captured at review/admission, not after a blocking preflight.
 * Stop disconnects in-flight transport; a body whose dispatch already won is always uncertain
 * until readback. Neither interruption nor a fresh adapter may replay a reserved operation.
 */
internal class ProviderDispatchAuthority(private val locallyAllowed: () -> Boolean = { true }) : AutoCloseable {
    private val generation = GlobalTaskCancellation.generation
    private val revoked = AtomicBoolean(false)
    private val connections = ConcurrentHashMap.newKeySet<HttpsURLConnection>()
    private val bindingChecks = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    init { checkActive() }
    /** Child reads never renew authority: the original gesture remains a live ancestor. */
    internal fun child(): ProviderDispatchAuthority {
        checkActive()
        return ProviderDispatchAuthority { checkActive(); true }
    }
    internal fun bindCheck(check: () -> Unit) { checkActive(); check(); bindingChecks.add(check) }
    fun checkActive() {
        check(!revoked.get() && AgentRuntimeGate.isEnabled() &&
            GlobalTaskCancellation.generation == generation && locallyAllowed()) {
            "Provider authority stopped/disabled; reload and review again. Reserved attempts require reconciliation."
        }
        bindingChecks.forEach { it() }
    }
    fun track(connection: HttpsURLConnection): AutoCloseable {
        checkActive()
        connections.add(connection)
        val registration = GlobalTaskCancellation.register(this) { it.close() }
        try { checkActive() } catch (error: Exception) {
            connections.remove(connection); registration.close(); connection.disconnect(); throw error
        }
        return AutoCloseable { connections.remove(connection); registration.close() }
    }
    override fun close() {
        revoked.set(true)
        bindingChecks.clear()
        connections.forEach { runCatching { it.disconnect() } }
        connections.clear()
    }
}

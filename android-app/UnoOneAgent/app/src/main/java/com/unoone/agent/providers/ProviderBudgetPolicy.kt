package com.unoone.agent.providers

import com.unoone.agent.core.guardian.ConnectorConsent
import com.unoone.agent.core.guardian.EgressPolicy

/** Pure reservation policy; ProviderService serializes read-modify-save under the vault lock.
 * A crash after reservation spends quota conservatively. No failed request refunds quota.
 * The vault/connector aggregate survives disconnect, scope changes and account switching.
 */
internal object ProviderBudgetPolicy {
    fun reserve(state: ProviderLocalState, consent: ProviderConsentRecord, url: String, bytes: Long, now: Long) {
        check(now >= consent.grantedAtMs) { "Clock moved before consent; explicit review required" }
        val manifest = consent.manifest
        EgressPolicy().also { it.consent(ConnectorConsent.grant(manifest, consent.grantedAtMs)) }
            .authorize(listOf(manifest), url, bytes, now)
        val day = now / 86_400_000
        check(day >= state.connectorDay && day >= consent.day) { "Clock moved backwards; quota held" }
        val total = if (state.connectorDay == day) state.connectorRequests else 0
        val count = if (consent.day == day) consent.requests else 0
        check(total in 0 until 2000 && count in 0 until manifest.max_requests_per_day) { "Daily connector request ceiling reached" }
        state.connectorDay = day; state.connectorRequests = total + 1
        consent.day = day; consent.requests = count + 1
    }
}

package com.unoone.agent.providers

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class ProviderBudgetPolicyTest {
    private val url = "https://gmail.googleapis.com/gmail/v1/users/me/messages"
    private fun consent(now: Long) = ProviderConsentRecord(ProviderGuardian.googleManifest("me@example.com", false, now), now)
    @Test fun quotaSurvivesSerializationNewAdaptersAndReconnect() {
        var state = ProviderLocalState(vaultId = "test")
        state.connectorConsent["me"] = consent(1000)
        repeat(2000) {
            ProviderBudgetPolicy.reserve(state, state.connectorConsent.getValue("me"), url, 10, 1000)
            state = providerJson.decodeFromString<ProviderLocalState>(providerJson.encodeToString(state))
        }
        assertTrue(runCatching { ProviderBudgetPolicy.reserve(state, state.connectorConsent.getValue("me"), url, 10, 1000) }.isFailure)
        state.connectorConsent.clear() // disconnect and fresh consent cannot reset connector total
        state.connectorConsent["other"] = consent(1001)
        assertTrue(runCatching { ProviderBudgetPolicy.reserve(state, state.connectorConsent.getValue("other"), url, 10, 1001) }.isFailure)
        ProviderBudgetPolicy.reserve(state, state.connectorConsent.getValue("other"), url, 10, 86_400_001)
        assertEquals(1, state.connectorRequests)
    }
    @Test fun expiredConsentAndClockRollbackCannotRenewOnConstruction() {
        val state = ProviderLocalState(vaultId = "test"); val consent = consent(1000)
        ProviderBudgetPolicy.reserve(state, consent, url, 10, 86_400_001)
        assertTrue(runCatching { ProviderBudgetPolicy.reserve(state, consent, url, 10, 1001) }.isFailure)
        assertTrue(runCatching { ProviderBudgetPolicy.reserve(state, consent, url, 10, consent.manifest.expires_at_ms) }.isFailure)
        assertTrue(runCatching { ProviderBudgetPolicy.reserve(state, consent, "https://evil.test/", 10, 86_400_001) }.isFailure)
    }
}

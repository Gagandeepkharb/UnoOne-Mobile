package com.unoone.agent.providers

internal class ProviderTransportFailure: IllegalStateException("Provider transport unavailable; any dispatched mutation requires reconciliation")
internal class ProviderHttpFailure(val code: Int, message: String): IllegalStateException(message)
internal data class ConnectedAppState(val name: String, val support: String, val authorization: String,
    val account: String? = null, val scopes: Set<String> = emptySet(), val expiresMs: Long? = null,
    val lastReadMs: Long? = null, val lastReadOperation: String = "", val handoffInstalled: Boolean = false) {
    /** Local evidence only. A valid-looking token is not a live connectivity guarantee. */
    fun authorizationLabel(): String = when {
        authorization == "LOCKED_OR_UNAVAILABLE" -> "Open UnoOne on the unlocked phone to inspect this connection"
        authorization == "UNCONFIGURED" -> "Google app configuration is needed"
        authorization == "DISCONNECTED" -> "Google is not connected"
        authorization == "MISSING_READ_SCOPES" -> "Required Google read permissions are missing"
        authorization.startsWith("EXPIRED —") -> "Local token expired — reconnect with Google"
        authorization.startsWith("TOKEN_PRESENT") -> "Google token present; current provider access is not yet verified"
        authorization.startsWith("EXPIRED_OR_REVOKED") -> "Google rejected the token — reconnect"
        authorization.startsWith("DENIED") -> "Google denied this read — review permissions"
        authorization.startsWith("TRANSPORT_UNAVAILABLE") -> "Network unavailable; account access is unknown"
        authorization.startsWith("REQUEST_FAILED") -> "Last Google request failed; no result inferred"
        else -> authorization
    }
    fun missing(required: Set<String>): Set<String> = required - scopes
}
internal object ConnectedAppsPolicy {
    fun google(configured: Boolean, locked: Boolean, account: String?, scopes: Set<String>, expiry: Long?, now: Long,
        lastRead: Long?, operation: String, observedError: String): ConnectedAppState {
        val status = when {
            locked -> "LOCKED_OR_UNAVAILABLE"
            !configured -> "UNCONFIGURED"
            account == null -> "DISCONNECTED"
            expiry == null || expiry <= now -> "EXPIRED — reconnect"
            observedError == "TRANSPORT_UNAVAILABLE" -> "TRANSPORT_UNAVAILABLE — access/revocation unknown; explicitly retry read"
            observedError.isNotBlank() -> "$observedError — reconnect/review; not readiness"
            !scopes.containsAll(READ_SCOPES) -> "MISSING_READ_SCOPES"
            else -> "TOKEN_PRESENT — not live-provider qualified"
        }
        return ConnectedAppState("Google", "Official SDK + Gmail/Calendar API implemented", status,
            account, scopes, expiry, lastRead, operation)
    }
    fun unsupported(name: String, installed: Boolean) = ConnectedAppState(name, "API NOT IMPLEMENTED",
        if(installed) "INSTALLED APP HANDOFF ONLY — not account connection" else "NO INSTALLED HANDLER", handoffInstalled=installed)
}

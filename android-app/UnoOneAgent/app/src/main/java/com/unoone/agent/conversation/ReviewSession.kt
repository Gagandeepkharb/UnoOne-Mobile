package com.unoone.agent.conversation

import com.unoone.agent.vaultbridge.VaultConnection

/** Immutable original local scope. Equality of account/vault alone cannot revive a locked session. */
internal data class ReviewSession(val epoch: Long, val vault: String?) {
    fun requireCurrent(currentEpoch: Long = VaultConnection.sessionEpoch(), currentVault: String? = VaultConnection.localVaultId()) {
        require(epoch==currentEpoch && vault==currentVault) { "Original review session revoked; drop review and Continue explicitly" }
    }
    companion object { fun capture()=ReviewSession(VaultConnection.sessionEpoch(),VaultConnection.localVaultId()) }
}

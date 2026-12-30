package com.unoone.agent.core.model

/** Installation is consulted only once, when migrating an absent selection. Never on load failure. */
object BrainSelectionPolicy {
    /**
     * The E4B profile no longer ships (owner decision 2026-10-24): a persisted E4B selection (or
     * a legacy E4B install) resolves to the E2B default instead of a separate profile. The legacy
     * flag is retained for call-site compatibility but can no longer select a distinct profile.
     */
    @Suppress("UNUSED_PARAMETER")
    fun resolve(savedManifestId: String?, verifiedLegacyE4bInstalled: Boolean): BrainModelSpec =
        BrainModelRegistry.resolveOrDefault(savedManifestId)
}
package com.unoone.agent

/**
 * Owner-facing wording for "the on-device brain is not loaded" (pure, JVM-tested).
 * Returns (title, detail), or null when the failure is something else and the generic
 * error step must be kept.
 */
internal object BrainUnavailableNotice {
    const val MODEL_UNAVAILABLE = "Local model unavailable; load admission required"
    const val TITLE = "Brain not loaded"
    const val DETAIL = "This request needs UnoOne's on-device brain, which is not loaded right now. " +
        "Open Model status to load or download it. Until then these still work: create, search and delete notes, " +
        "the time and date, opening apps, drafting a WhatsApp or email, and news or web lookups when online."

    /** Every failure the model-lease layer can raise while no brain is owned. */
    val UNAVAILABLE = setOf(
        MODEL_UNAVAILABLE,
        "Selection validation requires exact model owner",
        "Native load requires model ownership",
        "Selection is not initialized",
        "Selected model changed; request a new load",
        "Model selection epoch changed",
    )

    fun forFailure(
        failureMessage: String?,
        request: String,
        blocked: Boolean,
        blockReason: () -> String,
    ): Pair<String, String>? {
        if (failureMessage == null || failureMessage !in UNAVAILABLE) return null
        if (request.isBlank()) return null
        return if (blocked) "Security Block" to blockReason() else TITLE to DETAIL
    }
}

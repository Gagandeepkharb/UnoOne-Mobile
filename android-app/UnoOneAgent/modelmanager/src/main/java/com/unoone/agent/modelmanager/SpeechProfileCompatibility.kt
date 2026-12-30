package com.unoone.agent.modelmanager

/** Read-only compatibility for an ALREADY COMMITTED speech bundle when only resource review
 * metadata changed. Never a grant for an unactivated old stage; current caps/admission still apply.
 * URLs, hashes, sizes, model version, kind and folder must all remain exact. */
internal object SpeechProfileCompatibility {
    private fun payload(d: ModelDescriptor) = d.copy(
        files = d.files.map { it.copy(expansionLimitBytes = null) },
        speechWorkingSetEstimateBytes = null, speechResourceReview = null)
    fun samePayload(previous: ModelDescriptor, current: ModelDescriptor): Boolean = payload(previous) == payload(current)
}

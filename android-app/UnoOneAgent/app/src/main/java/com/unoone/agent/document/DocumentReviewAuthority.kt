package com.unoone.agent.document

/** Native-only, one-shot and generation-bound. Neither source nor model can mint a review. */
class DocumentReviewAuthority(private val enabled: () -> Boolean, private val generation: () -> Long) {
    private var nextId = 0L
    private var pending: DocumentOutputReview? = null
    @Synchronized fun issue(summary: DocumentSummaryPolicy.Summary, action: DocumentOutputAction): DocumentOutputReview? {
        pending = if (enabled()) DocumentOutputReview(++nextId, summary, action, generation()) else null
        return pending
    }
    @Synchronized fun invalidate() { pending = null }
    @Synchronized fun consume(review: DocumentOutputReview, current: DocumentSummaryPolicy.Summary?): Boolean {
        if (pending != review) return false
        pending = null // consumed even if stale; retry requires a fresh native review
        return enabled() && review.generation == generation() && review.summary == current
    }
}

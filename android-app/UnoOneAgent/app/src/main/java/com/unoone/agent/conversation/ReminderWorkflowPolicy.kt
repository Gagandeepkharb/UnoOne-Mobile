package com.unoone.agent.conversation

import com.unoone.agent.providers.REVIEW_TTL

internal object ReminderWorkflowPolicy {
    fun requireCurrent(review: ReminderNativeReview, current: ReminderNativeReview?, revision: Long,
        generation: Long, statuses: List<String>, now: Long) {
        review.origin.requireCurrent()
        require(review==current && revision==review.workflowRevision && generation==review.generation)
        require(now-review.preparedMs in 0 until REVIEW_TTL)
        require(ConversationPolicy.dependencySatisfied(review.dependent,statuses))
    }
}

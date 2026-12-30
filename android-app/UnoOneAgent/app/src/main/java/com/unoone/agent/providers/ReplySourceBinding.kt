package com.unoone.agent.providers

import kotlinx.serialization.Serializable

/** Host generated immutable provenance. A serialized copy is NOT live authorization. */
@Serializable data class ReplySourceBinding(
    val workflowId: String, val threadId: String, val taskId: String,
    val agentId: String, val personId: String, val replicaId: String,
    val personaRevision: Long, val contextRevision: Long, val workflowRevision: Long,
    val account: String, val folder: String, val messageId: String,
    val sourceDigest: String, val reply: Reply
) {
    fun validate(review: Review) {
        require(review.task_id == taskId && review.owner_replica == replicaId)
        require(review.account == account && review.container == folder)
        require(sourceDigest.matches(Regex("[a-f0-9]{64}")))
        identifier(messageId); require(threadId.isNotBlank() && workflowRevision >= 0)
        val draft = when (val m = review.mutation) {
            is ProviderMutation.SaveDraft -> m.draft
            is ProviderMutation.Send -> m.draft
            else -> error("Selected-email binding is mail-only")
        }
        require(draft.reply == reply) { "Source reply metadata changed; reselect and review" }
    }
}

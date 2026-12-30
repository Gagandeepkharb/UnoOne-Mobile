package com.unoone.agent.ui.chat

import com.unoone.agent.storage.entity.ConversationThreadEntity

/**
 * Which conversation a screen with no thread selected should use. Pure and JVM-tested.
 * The list is the drawer's (newest activity first; it can include archived threads that
 * still own unresolved work — those are never resumed implicitly).
 */
internal object ThreadContinuity {
    /** The latest live (non-archived) thread, or null when there is none. */
    fun latest(threads: List<ConversationThreadEntity>): String? =
        threads.filter { !it.archived }.maxByOrNull { it.lastActiveAt }?.id

    /** Continue the latest live conversation; mint a new id only when there is none. */
    fun resumeOrNew(threads: List<ConversationThreadEntity>, newId: () -> String = { java.util.UUID.randomUUID().toString() }): String =
        latest(threads) ?: newId()
}

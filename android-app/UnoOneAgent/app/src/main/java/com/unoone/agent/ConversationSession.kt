package com.unoone.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Ephemeral speech candidate. The UI never infers a new message from stored history. */
internal data class ReadAloudReply(val threadId: String, val text: String, val generation: Long) {
    fun forThread(visible: String?, currentGeneration: Long): String? =
        text.takeIf { visible == threadId && currentGeneration == generation && it.isNotBlank() }
}

/**
 * Transcript identity only; deliberately confers no native task or voice approval authority.
 *
 * [threadId] groups the run into the ongoing chat thread the user is in (thread continuity,
 * recall, drawer). Blank keeps the legacy per-command semantics — one run, its own thread.
 */
internal class ConversationSession(
    val id: String,
    val inputType: String,
    val threadId: String = "",
) : AbstractCoroutineContextElement(Key) {
    // Per request, never shared across identical replies to successive questions.
    var answerHandled = false
    var pendingReadAloud: String? = null
    companion object Key : CoroutineContext.Key<ConversationSession>
}
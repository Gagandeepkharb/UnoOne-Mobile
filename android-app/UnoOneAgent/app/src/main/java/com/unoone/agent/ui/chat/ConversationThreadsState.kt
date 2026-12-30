package com.unoone.agent.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.unoone.agent.storage.dao.ConversationTurnDao
import com.unoone.agent.storage.entity.ConversationThreadEntity
import com.unoone.agent.storage.entity.ConversationTurnEntity
import kotlinx.coroutines.flow.emptyFlow

/**
 * Shared conversation-thread collectors for every host screen (Stage 5 consolidation: the old
 * advanced panel becomes the single home and hosts both lanes). One pinned read per screen —
 * Room @Query returns a NEW Flow per call, so pinning to inputs avoids tearing down collection on
 * every recomposition, exactly as ChatScreen does.
 */
internal data class ConversationThreads(
    val threads: List<ConversationThreadEntity>,
    val settledTurns: List<ConversationTurnEntity>
)

@Composable
internal fun collectConversationThreads(
    dao: ConversationTurnDao?,
    activeThreadId: String?
): ConversationThreads {
    val threadsFlow = remember(dao) { dao?.observeThreads() ?: emptyFlow<List<ConversationThreadEntity>>() }
    val threadsState = threadsFlow.collectAsState(initial = emptyList<ConversationThreadEntity>())
    val turnsFlow = remember(dao, activeThreadId) {
        (activeThreadId?.let { id -> dao?.observeThreadTurns(id) })
            ?: emptyFlow<List<ConversationTurnEntity>>()
    }
    // collectAsState retains the prior value across flow changes. Never display or read
    // another thread's content while Room loads the selected conversation.
    val turnsState = androidx.compose.runtime.key(dao, activeThreadId) {
        turnsFlow.collectAsState(initial = emptyList<ConversationTurnEntity>())
    }
    return ConversationThreads(threads = threadsState.value, settledTurns = turnsState.value)
}
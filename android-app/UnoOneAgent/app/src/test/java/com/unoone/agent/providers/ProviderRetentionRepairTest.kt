package com.unoone.agent.providers

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ProviderRetentionRepairTest {
    private fun entry(status: CommitStatus): PreparedEntry {
        val r=Review(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"a@example.test","INBOX",UUID.randomUUID().toString(),1000,ProviderMutation.SaveDraft(Draft(listOf("b@example.test"),"subject","x".repeat(16000))))
        return PreparedEntry(r,r.digest(),status)
    }
    @Test fun repeatedAbandonedLargeDraftsAreErasableButEveryAttemptReceiptSurvives() {
        val state=ProviderLocalState(vaultId=UUID.randomUUID().toString())
        val uncertain=entry(CommitStatus.NEEDS_RECONCILIATION); val terminal=entry(CommitStatus.VERIFIED); val rejected=entry(CommitStatus.REJECTED)
        state.entries.addAll(listOf(uncertain,terminal,rejected))
        repeat(300) {
            state.entries+=entry(CommitStatus.PREPARED)
            assertEquals(1,ProviderRetention.discardUnattempted(state))
            assertEquals(listOf(uncertain,terminal,rejected),state.entries)
        }
        assertEquals(0,ProviderRetention.discardUnattempted(state))
        assertTrue(state.entries.none { it.status==CommitStatus.PREPARED })
        val other=ProviderLocalState(vaultId=UUID.randomUUID().toString(),entries=mutableListOf(entry(CommitStatus.PREPARED)))
        ProviderRetention.discardUnattempted(other); assertEquals(3,state.entries.size)
    }
}

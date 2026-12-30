package com.unoone.agent.peersync

import com.unoone.agent.personal.PersonalLedger
import com.unoone.agent.personal.PersonalAction
import com.unoone.agent.personal.PersonalRequest
import org.junit.Assert.*
import org.junit.Test

class PeerRunTest {
    @Test fun partialAcksAndShortPagesContinueUntilBound() {
        val run = PeerRun(PeerCounts(40, 5, 2), PAGE_LIMIT)
        assertTrue(run.recorded(PeerCounts(40, 6, 2), true))
        assertTrue(run.recorded(PeerCounts(40, 6, 3), false))
        assertTrue(run.recorded(PeerCounts(40, 8, 4), false))
        assertFalse(run.recorded(PeerCounts(40, 12, 4), true))
        assertTrue(run.summary.contains("local positions: 7."))
        assertTrue(run.summary.contains("incoming positions: 2."))
        assertThrows(IllegalArgumentException::class.java) { PeerRun(PeerCounts(0, 0, 0), PAGE_LIMIT + 1) }
        assertThrows(IllegalArgumentException::class.java) { PeerCounts(2, 3, 0) }
    }
    @Test fun replayAndEmptyProbeNeverSpin() {
        val stalled = PeerRun(PeerCounts(9, 0, 3), PAGE_LIMIT)
        assertFalse(stalled.recorded(PeerCounts(9, 0, 3), false))
        val run = PeerRun(PeerCounts(0, 0, 3), PAGE_LIMIT)
        assertTrue(run.recorded(PeerCounts(0, 0, 4), false))
        assertFalse(run.recorded(PeerCounts(0, 0, 4), true))
        assertTrue(run.reason.contains("empty page"))
        assertFalse(PeerRun(PeerCounts(9, 0, 0), 1).recorded(PeerCounts(9, 8, 8), false))
    }
    @Test fun archiveIsExcludedEvenBeforeAdoptionAndMarkersCount() {
        val ledger = PersonalLedger.fresh(PersonalLedger.id())
        val local = PeerOffer(1, ledger.replica_id, ledger.view().agent.person_id, ledger.view().agent.agent_id, "a".repeat(64))
        val peer = local.copy(replica_id = PersonalLedger.id(), fingerprint = "b".repeat(64))
        val state = PeerState(1, ledger.local_vault_id, local, "test")
        val review = state.approve(peer, PeerSelection(false, emptyList()), IdentityChoice.KEEP_SEPARATE_REVIEW, true, ledger)
        assertNull(review.page(ledger, 0).changes.single().payload)
        assertEquals(1L, PeerCounts.read(review, ledger).pending)
        val unified = state.approve(peer, PeerSelection(false, emptyList()), IdentityChoice.UNIFY_ARCHIVE, true, ledger)
        assertEquals(0L, PeerCounts.read(unified, ledger).pending)
        assertTrue(unified.page(ledger, 0).changes.isEmpty())
    }
    @Test fun queuedWorkCannotOutliveStopVaultOrOfflinePolicy() {
        val boundary = PeerCommitBoundary()
        val ticket = PeerTicket(boundary.ticket(), 8)
        assertTrue(ticket.valid(boundary.ticket(), 8, true, false))
        assertFalse(ticket.valid(boundary.ticket(), 8, true, true))
        assertFalse(ticket.valid(boundary.ticket(), 8, false, false))
        assertFalse(ticket.valid(boundary.ticket(), 9, true, false))
        boundary.stop()
        assertFalse(ticket.valid(boundary.ticket(), 8, true, false))
    }
    @Test fun laterPartialFailureIsNotHiddenByEarlierCommit() {
        val boundary = PeerCommitBoundary(); val t = boundary.ticket()
        boundary.commit(t, true) { Unit }
        assertThrows(IllegalStateException::class.java) { boundary.commit(t, true) { error("cursor write failed") } }
        boundary.stop()
        assertTrue(boundary.lastStopOutcome.contains("partial"))
    }
    @Test fun sharedPagesResumeAtSavedCursorAfterInterruptedMerge() {
        var a = PersonalLedger.fresh(PersonalLedger.id())
        var b = PersonalLedger.fresh(PersonalLedger.id())
        fun offer(l: PersonalLedger, pin: String) = PeerOffer(1, l.replica_id, l.view().agent.person_id,
            l.view().agent.agent_id, pin.repeat(64))
        val left = offer(a, "a"); val right = offer(b, "b")
        val selection = PeerSelection(true, emptyList())
        val sender = PeerState(1, a.local_vault_id, left, "a").approve(right, selection, IdentityChoice.UNIFY_ARCHIVE, true, a)
        var receiver = PeerState(1, b.local_vault_id, right, "b").approve(left, selection, IdentityChoice.UNIFY_ARCHIVE, true, b)
        a = sender.receive(receiver.page(b, 0)).mergeInto(a)
        receiver = receiver.receive(sender.page(a, 0)); b = receiver.mergeInto(b)
        repeat(10) { n ->
            a = a.apply(PersonalRequest(PersonalLedger.id(), a.view().revision, PersonalAction.PERSONA,
                null, "Name $n", "", null, a.replica_id), 1000L)
        }
        val first = sender.page(a, 0)
        assertEquals(8, first.changes.size)
        b = receiver.receive(first).mergeInto(b) // ledger persisted, cursor still old
        val run = PeerRun(PeerCounts.read(receiver, b), PAGE_LIMIT)
        do {
            val page = sender.page(a, receiver.received.size.toLong())
            receiver = receiver.receive(page); b = receiver.mergeInto(b)
            val more = run.recorded(PeerCounts.read(receiver, b), page.changes.isEmpty())
        } while (more)
        assertEquals(10, receiver.received.size)
        assertEquals("Name 9", b.view().agent.display_name)
        assertEquals(0L, PeerCounts.read(receiver, b).total)
    }
}

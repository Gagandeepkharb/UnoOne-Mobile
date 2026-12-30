package com.unoone.agent.life

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DigestReadinessTest {
    @Test fun transientDisconnectCanRecoverBeforeADraftOpens() = runBlocking {
        var polls = 0
        val result = awaitDigestReadiness({ polls++ }) {
            if (polls < 2) DigestReadiness.DISCONNECTED else DigestReadiness.READY
        }
        assertEquals(DigestReadiness.READY, result)
        assertEquals(2, polls)
    }

    @Test fun lockMayClearButAnOptOutOrStopEndsTheWaitImmediately() = runBlocking {
        var polls = 0
        val result = awaitDigestReadiness({ polls++ }) {
            when (polls) {
                0 -> DigestReadiness.LOCKED
                1 -> DigestReadiness.BLOCKED
                else -> DigestReadiness.READY
            }
        }
        assertEquals(DigestReadiness.BLOCKED, result)
        assertEquals(1, polls)
    }

    @Test fun offlineRevokedExpiredAndReadyAreNeverDelayed() = runBlocking {
        for (state in listOf(DigestReadiness.BLOCKED, DigestReadiness.READY)) {
            assertEquals(state, awaitDigestReadiness({ fail("unexpected wait") }) { state })
        }
    }

    @Test fun prolongedDisconnectIsBoundedAndReportsTheLastCheck() = runBlocking {
        var waited = 0L
        assertEquals(DigestReadiness.DISCONNECTED, awaitDigestReadiness({ waited += it }) {
            DigestReadiness.DISCONNECTED
        })
        assertTrue(waited in 60_000L..300_000L)
        assertEquals("Your phone stayed locked or asleep. This WhatsApp update was skipped.",
            DigestReadiness.LOCKED_NOTICE)
    }

    @Test(expected = CancellationException::class)
    fun cancelledWorkDoesNotProceedToADraft() {
        runBlocking { awaitDigestReadiness({ throw CancellationException() }) { DigestReadiness.LOCKED } }
    }
}

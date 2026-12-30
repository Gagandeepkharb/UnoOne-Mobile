package com.unoone.agent.peersync

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PeerCommitBoundaryTest {
    @Test fun stopWinningBeforeCommitPreventsAllPersistence() {
        val boundary = PeerCommitBoundary(); val ticket = boundary.ticket(); var writes = 0
        boundary.stop()
        assertThrows(IllegalStateException::class.java) { boundary.commit(ticket, true) { writes++ } }
        assertEquals(0, writes)
    }
    @Test fun stopBetweenTwoWritesWaitsAndReportsCommitAlreadyWon() {
        val boundary = PeerCommitBoundary(); val ticket = boundary.ticket()
        val ledgerSaved = CountDownLatch(1); val continueCommit = CountDownLatch(1); val stopStarted = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val writes = mutableListOf<String>()
            val commit = executor.submit { boundary.commit(ticket, true) {
                writes += "ledger"; ledgerSaved.countDown()
                check(continueCommit.await(5, TimeUnit.SECONDS)); writes += "cursor"
            } }
            assertTrue(ledgerSaved.await(5, TimeUnit.SECONDS))
            val stop = executor.submit { stopStarted.countDown(); boundary.stop() }
            assertTrue(stopStarted.await(5, TimeUnit.SECONDS))
            assertFalse("Stop cannot return half-way through persistence", stop.isDone)
            continueCommit.countDown(); commit.get(5, TimeUnit.SECONDS); stop.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("ledger", "cursor"), writes)
            assertEquals("Local commit already completed before Stop", boundary.lastStopOutcome)
            assertFalse(boundary.isCurrent(ticket))
        } finally { continueCommit.countDown(); executor.shutdownNow() }
    }
}

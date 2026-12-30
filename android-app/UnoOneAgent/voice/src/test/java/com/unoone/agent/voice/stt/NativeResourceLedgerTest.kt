package com.unoone.agent.voice.stt
import org.junit.Assert.*
import org.junit.Test
class NativeResourceLedgerTest {
    @Test fun createStreamFailureThenThrowingParentReleaseCannotRetryInOuterFinally() {
        var calls=0; var quarantined=false
        val ledger=NativeResourceLedger { quarantined=true }
        val parent=ledger.own(Any()) { calls++; error("native may already be freed") }
        try { error("createStream failure") } catch (_: Exception) { assertFalse(ledger.close(parent)) }
        assertFalse(ledger.close(parent)) // outer activation cleanup
        assertEquals(1,calls); assertTrue(quarantined); assertEquals(1,ledger.retainedCount())
        assertTrue(runCatching { ledger.own(Any()) {} }.isFailure) // no fallback
    }
    @Test fun probeFailureRetainsStreamEvenIfParentCouldClose() {
        val ledger=NativeResourceLedger {}
        val parent=ledger.own(Any()) {}
        var probeCloses=0
        val probe=ledger.own(Any()) { probeCloses++; error("probe destruction unknown") }
        assertFalse(ledger.close(probe)); assertTrue(ledger.isUncertain())
        assertTrue(ledger.close(parent)) // not evidence the separate stream closed
        assertEquals(1,ledger.retainedCount()); assertFalse(ledger.close(probe)); assertEquals(1,probeCloses)
    }
    @Test fun serviceCloseFailurePropagatesRetainsAndBlocksFallbackFactory() {
        var closes=0; var uncertain: Any?=null
        val native=Any()
        val gate=NativeLifecycleGate<Any>(onUncertain={uncertain=it}) { closes++; error("failed service destruction") }
        assertTrue(gate.initialize {native})
        assertFalse(gate.close()); assertFalse(gate.close())
        assertSame(native,uncertain); assertTrue(gate.isQuarantined()); assertFalse(gate.hasResource())
        assertFalse(gate.initialize {error("must not allocate fallback")}); assertEquals(1,closes)
    }
    @Test fun invalidatedCandidateCloseFailureIsAlsoRetained() {
        var closes=0; var uncertain: Any?=null
        val gate=NativeLifecycleGate<Any>(onUncertain={uncertain=it}) { closes++; false }
        val native=Any()
        assertFalse(gate.initialize {gate.invalidate();native})
        assertFalse(gate.close()); assertSame(native,uncertain); assertEquals(1,closes)
    }
}

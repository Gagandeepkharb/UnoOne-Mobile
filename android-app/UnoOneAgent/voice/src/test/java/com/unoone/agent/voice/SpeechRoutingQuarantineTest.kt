package com.unoone.agent.voice

import org.junit.Assert.*
import org.junit.Test

class SpeechRoutingQuarantineTest {
    @Test fun failedRoutingRestorationRevokesRetainedAndFreshAdmissionEvenAfterSuccessfulNativeClose() {
        val state = SpeechSafetyState()
        val oldWake = Any()
        state.adopt(oldWake, 1024)
        assertTrue(state.isSafe())
        // The exact process latch called by VoiceModule's SpeechSelectionIndeterminate handler.
        state.quarantineRouting()
        assertFalse(state.isSafe())
        assertThrows(IllegalStateException::class.java) { state.requireSafe() }
        // Destruction is permitted but cannot establish durable routing certainty.
        state.closed(oldWake, true)
        assertEquals(0L, state.residentBytes())
        assertFalse(state.isSafe())
        assertThrows(IllegalStateException::class.java) { state.adopt(Any(), 1024) }
        state.quarantineRouting()
        assertFalse(state.isSafe())
    }

    @Test fun unrelatedSuccessfulCloseCannotClearNativeUncertaintyEither() {
        val state = SpeechSafetyState()
        val uncertain = Any()
        state.adopt(uncertain, 100)
        state.closed(uncertain, false)
        state.closed(Any(), true)
        assertFalse(state.isSafe())
        assertThrows(IllegalStateException::class.java) { state.requireSafe() }
        assertEquals(100L, state.residentBytes())
    }
}

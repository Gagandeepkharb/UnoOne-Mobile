package com.unoone.agent.voice

import org.junit.Assert.*
import org.junit.Test
import com.unoone.agent.voice.UtteranceCompletionPolicy.TerminalReason

class UtteranceCompletionPolicyTest {
    /**
     * 2026-12-12 owner live defect replaced the old cutoffHasZeroDispatchAndApproval guard:
     * on the phone, sentences longer than the buffer were DECODED by STT and then thrown away
     * ("That recording reached its limit" repeating) because DURATION_CUTOFF text was ineligible.
     * Decoded text at a duration cutoff is still speech — it dispatches. A cutoff with NO text
     * keeps the shorter-command cue; CANCELLED never dispatches.
     */
    @Test fun cutoffDecodedTextStillDispatches_ownerDefect_2026_12_12() {
        for (text in listOf("send message", "yes", "confirm")) {
            assertTrue(UtteranceCompletionPolicy.eligible(TerminalReason.DURATION_CUTOFF, text))
        }
        assertFalse(UtteranceCompletionPolicy.eligible(TerminalReason.DURATION_CUTOFF, ""))
        assertFalse(UtteranceCompletionPolicy.eligible(TerminalReason.DURATION_CUTOFF, null))
    }
    @Test fun completedAndManualRemainEligible() {
        assertTrue(UtteranceCompletionPolicy.eligible(TerminalReason.SILENCE, "open notes"))
        assertTrue(UtteranceCompletionPolicy.eligible(TerminalReason.MANUAL_DONE, "confirm"))
    }
    @Test fun emptyAndCancelledNeverEligible() {
        for (reason in TerminalReason.values()) {
            assertFalse(UtteranceCompletionPolicy.eligible(reason, " "))
            assertFalse(UtteranceCompletionPolicy.eligible(reason, null))
        }
        assertFalse(UtteranceCompletionPolicy.eligible(TerminalReason.CANCELLED, "confirm"))
    }
    @Test fun exactStopRemainsIndependentOfOrdinaryAdmission() {
        assertTrue(VoiceControlPolicy.isStop("UnoOne stop"))
        assertTrue(VoiceControlPolicy.isStop("cancel"))
        assertFalse(VoiceControlPolicy.isStop("stop after sending"))
    }
}

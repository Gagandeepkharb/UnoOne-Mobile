package com.unoone.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAgentRuntimeTest {
    @Test fun reminderPlaybackReturnsToWakeListeningAfterLastOwner() {
        VoiceAgentRuntime.transition(VoiceAgentState.WAKE_LISTENING)
        val first = VoiceService.acquireAgentSpeech()
        val second = VoiceService.acquireAgentSpeech()
        try {
            VoiceAgentRuntime.transition(VoiceAgentState.SPEAKING)
            VoiceService.endAgentSpeech(first)
            assertEquals(VoiceAgentState.SPEAKING, VoiceAgentRuntime.state)
            VoiceService.endAgentSpeech(second)
            assertEquals(VoiceAgentState.WAKE_LISTENING, VoiceAgentRuntime.state)
        } finally {
            VoiceService.endAgentSpeech(first)
            VoiceService.endAgentSpeech(second)
            VoiceAgentRuntime.clearForDisable()
        }
    }

    @Test fun finishingSpeechCannotOverrideANewerDecision() {
        VoiceAgentRuntime.transition(VoiceAgentState.PROCESSING)
        val owner = VoiceService.acquireAgentSpeech()
        VoiceAgentRuntime.transition(VoiceAgentState.SPEAKING)
        VoiceAgentRuntime.transition(VoiceAgentState.WAITING_FOR_CONFIRMATION)
        VoiceService.endAgentSpeech(owner)
        assertEquals(VoiceAgentState.WAITING_FOR_CONFIRMATION, VoiceAgentRuntime.state)
        VoiceAgentRuntime.clearForDisable()
    }

    @Test fun interruptedReadAloudRestoresThePriorState() {
        VoiceAgentRuntime.transition(VoiceAgentState.PAUSED)
        val owner = VoiceService.acquireAgentSpeech()
        VoiceAgentRuntime.transition(VoiceAgentState.SPEAKING)
        VoiceService.endAgentSpeech(owner)
        assertEquals(VoiceAgentState.PAUSED, VoiceAgentRuntime.state)
        VoiceAgentRuntime.clearForDisable()
    }

    @Test
    fun stateTransitionsAreObservableAndDisableClearsPrivateState() {
        val match = requireNotNull(WakePhraseMatcher.match("Uno open WhatsApp"))
        VoiceAgentRuntime.recordWake("Uno open WhatsApp", match)
        VoiceAgentRuntime.transition(VoiceAgentState.PROCESSING, "test")
        assertEquals(VoiceAgentState.PROCESSING, VoiceAgentRuntime.diagnostics.value.state)
        assertTrue(VoiceAgentRuntime.diagnostics.value.extractedCommand.isNotBlank())

        VoiceAgentRuntime.clearForDisable()

        val disabled = VoiceAgentRuntime.diagnostics.value
        assertEquals(VoiceAgentState.DISABLED, disabled.state)
        assertEquals("", disabled.rawTranscript)
        assertEquals("", disabled.extractedCommand)
    }
}

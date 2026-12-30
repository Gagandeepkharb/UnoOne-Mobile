package com.unoone.agent.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceReadinessTest {
    @Test fun setupCachesPresenceAndAbsenceUntilExpiryOrInventoryChange() {
        var now = 0L
        val cache = SpeechPresenceCache { now }
        assertFalse(cache.read(1) { false })
        now = 59_999
        assertFalse(cache.read(1) { error("unexpected verification") })
        assertTrue(cache.read(2) { true })
        assertTrue(cache.read(2) { error("unexpected verification") })
        now += 60_000
        assertFalse(cache.read(2) { false })
        assertTrue(cache.read(3) { true })
        assertFalse(cache.read(4) { false })
    }

    @Test fun wakeRejectsAmbientSpeechFuzzyAliasesAndUnreliablePayloads() {
        val policy = UtteranceCompletionPolicy
        for (text in listOf("WHO ISMAGANDEE", "PRISMATI", "WHAT ARE THE TOP TWO NEWS TO DAY", "you know open calendar")) {
            assertNull(policy.confirmWake(text))
        }
        assertEquals("open calendar", policy.confirmWake("UnoOne open calendar")?.command)
        assertFalse(policy.reliable("open calendar", .3f))
        assertFalse(policy.reliable("yes yes yes yes", 1f))
        assertFalse(policy.reliable("x", 1f))
        assertTrue(policy.reliable("open calendar", .86f))
        assertEquals("I didn't catch that. Tap the microphone to try again.", policy.UNCLEAR)
    }
}

package com.unoone.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Owner report 2026-11-15: "it says Listening but spoken commands never work". */
class WakeLaneTruthTest {
    private fun state(mic: Boolean, kws: Boolean, stt: Boolean, waited: Long) = WakeLaneTruth.state(mic, kws, stt, waited)

    @Test fun `wake listening requires both a keyword spotter and a decoder`() {
        assertEquals(WakeLaneTruth.State.LISTENING, state(true, true, true, 0))
        assertEquals(WakeLaneTruth.State.STARTING, state(true, true, false, 0))
        assertEquals(WakeLaneTruth.State.NO_ENGINE, state(true, false, true, 10_000))
        // no engine at all: never "listening", however long it waits
        for (waited in listOf(0L, 500L, 3_999L)) assertEquals(WakeLaneTruth.State.STARTING, state(true, false, false, waited))
        for (waited in listOf(8_000L, 60_000L, 86_400_000L)) assertEquals(WakeLaneTruth.State.NO_ENGINE, state(true, false, false, waited))
    }

    @Test fun `no microphone permission outranks everything`() {
        for (kws in listOf(true, false)) for (stt in listOf(true, false))
            assertEquals(WakeLaneTruth.State.NO_MIC, state(false, kws, stt, 10_000))
    }

    @Test fun `the word listening appears only in the listening text and title`() {
        for (s in WakeLaneTruth.State.values()) {
            val text = WakeLaneTruth.text(s); val title = WakeLaneTruth.title(text)
            if (s == WakeLaneTruth.State.LISTENING) {
                assertTrue(text.startsWith("Listening locally")); assertEquals("UnoOne listening locally", title)
                assertFalse(WakeLaneTruth.needsSetupTap(text))
            } else {
                assertTrue("$s: $text", text.startsWith("Not listening") || text.contains("not listening yet"))
                assertEquals("UnoOne voice is not listening", title)
            }
        }
        assertTrue(WakeLaneTruth.needsSetupTap(WakeLaneTruth.NO_ENGINE)); assertTrue(WakeLaneTruth.needsSetupTap(WakeLaneTruth.NO_MIC))
        assertFalse(WakeLaneTruth.needsSetupTap(WakeLaneTruth.STARTING))
        // in-flight texts the service already uses keep the listening title
        assertEquals("UnoOne listening locally", WakeLaneTruth.title("Wake detected — capturing command..."))
    }

    @Test fun `the missing-model text says what is wrong and where to fix it`() {
        assertTrue(WakeLaneTruth.NO_ENGINE.contains("no offline voice model is ready"))
        assertTrue(WakeLaneTruth.NO_ENGINE.contains("On-device Languages"))
        assertEquals("language_packs", WakeLaneTruth.SETUP_ROUTE)
    }

    @Test fun `review 4 - listening is a whitelist and resume never claims listening without a running mic`() {
        for (t in listOf("Paused while a phone or voice call is active", "Speech barge-in unsupported — use UI Stop",
            "Foreground task active — use Stop to cancel", "Processing command locally...", "some future error text"))
            assertEquals(WakeLaneTruth.TITLE_NEUTRAL, WakeLaneTruth.title(t))
        assertEquals(WakeLaneTruth.TITLE_LISTENING, WakeLaneTruth.title("Listening for command..."))
        assertEquals(WakeLaneTruth.NO_MIC, WakeLaneTruth.resumeText(micPermission = false, recording = false))
        assertEquals(WakeLaneTruth.NO_MIC, WakeLaneTruth.resumeText(micPermission = false, recording = true))
        assertEquals(WakeLaneTruth.STARTING, WakeLaneTruth.resumeText(micPermission = true, recording = false))
        assertEquals(WakeLaneTruth.LISTENING, WakeLaneTruth.resumeText(micPermission = true, recording = true))
    }

    @Test fun `review 5 - only the exact capturing texts get the listening title`() {
        for (t in listOf("Listening paused during a call", "Listening unavailable — microphone in use by another app", "Listening stopped", "Wake detected — but recogniser failed"))
            assertEquals(t, WakeLaneTruth.TITLE_NEUTRAL, WakeLaneTruth.title(t))
        for (t in WakeLaneTruth.HEARING) assertEquals(WakeLaneTruth.TITLE_LISTENING, WakeLaneTruth.title(t))
        assertEquals(WakeLaneTruth.NO_ENGINE, WakeLaneTruth.resumeText(micPermission = true, recording = true, engineReady = false))
        assertEquals(WakeLaneTruth.TITLE_NOT_LISTENING, WakeLaneTruth.title(WakeLaneTruth.STOPPED))
    }
}

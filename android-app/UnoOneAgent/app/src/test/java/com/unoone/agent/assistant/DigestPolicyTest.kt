package com.unoone.agent.assistant

import org.junit.Assert.*
import org.junit.Test

/** Pure JVM battery for the digest/alert policy (bounded lines, quiet hours, hourly cap). */
class DigestPolicyTest {

    @Test fun `digest is bounded to at most three lines with hard clips`() {
        val longSender = "s".repeat(100)
        val longText = "t".repeat(600)
        val lines = DigestPolicy.waDigest(listOf(
            longSender to longText,
            "b" to "hello",
            "c" to "world",
            "d" to "overflow",
            "e" to "overflow2",
            "f" to "overflow3",
            "g" to "overflow4",
        ))
        // Round 1 (2026-11-16): MAX_LINES 3 → 5 (room for the per-channel reservation).
        assertEquals(5, DigestPolicy.MAX_LINES)
        assertEquals(DigestPolicy.MAX_LINES, lines.size)
        assertEquals("s".repeat(DigestPolicy.MAX_SENDER), lines[0].heading)
        assertEquals("t".repeat(DigestPolicy.MAX_SNIPPET), lines[0].snippet)
        assertEquals("hello", lines[1].snippet)
    }

    @Test fun `empty input yields empty digest - nothing invented`() {
        assertTrue(DigestPolicy.waDigest(emptyList()).isEmpty())
    }

    @Test fun `fresh state may alert and starts the window`() {
        // A far-from-epoch "now" (a fresh store decodes hourWindowStart=0, so the
        // hour delta is what anchors the first window) — realistic installed clock.
        val state = DigestPolicy.AlertState()
        val decision = DigestPolicy.evaluate(state, AssistantPrefs(maxAlertsPerHour = 3), now = 100_000_000_000L, quiet = false)
        assertTrue(decision.mayAlert)
        assertEquals(1, decision.newState.alertsThisHour)
        assertEquals(100_000_000_000L, decision.newState.hourWindowStart)
        assertEquals("ok", decision.reason)
        // The input state itself is never mutated.
        assertEquals(0, state.alertsThisHour)
    }

    @Test fun `hourly cap suppresses within the window`() {
        val now = 2_000_000L
        val state = DigestPolicy.AlertState(alertsThisHour = 3, hourWindowStart = now - 60_000L)
        val decision = DigestPolicy.evaluate(state, AssistantPrefs(), now, quiet = false)
        assertFalse(decision.mayAlert)
        assertTrue(decision.reason.contains("cap"))
        // Suppressed decisions keep the caller's state untouched (commit-safe no-op).
        assertEquals(state, decision.newState)
    }

    @Test fun `sliding window resets after a full hour`() {
        val now = 2_000_000L
        val state = DigestPolicy.AlertState(alertsThisHour = 3, hourWindowStart = now - 3_600_001L)
        val decision = DigestPolicy.evaluate(state, AssistantPrefs(), now, quiet = false)
        assertTrue(decision.mayAlert)
        assertEquals(1, decision.newState.alertsThisHour)
        assertEquals(now, decision.newState.hourWindowStart)
    }

    @Test fun `quiet hours fully suppress and keep bookkeeping untouched`() {
        val state = DigestPolicy.AlertState(alertsThisHour = 1, hourWindowStart = 7L, lastAlertAt = 9L)
        val decision = DigestPolicy.evaluate(state, AssistantPrefs(), now = 1_000L, quiet = true)
        assertFalse(decision.mayAlert)
        assertEquals("quiet hours", decision.reason)
        assertEquals(state, decision.newState)
    }

    @Test fun `alert state encode decode roundtrip and corrupt-tolerant decode`() {
        val encoded = DigestPolicy.AlertState(2, 123L, 456L).encode()
        assertEquals(DigestPolicy.AlertState(2, 123L, 456L), DigestPolicy.decodeAlertState(encoded))
        assertEquals(DigestPolicy.AlertState(), DigestPolicy.decodeAlertState(null))
        assertEquals(DigestPolicy.AlertState(), DigestPolicy.decodeAlertState("garbage"))
        // Partial state decodes with zeros for missing fields, never throws.
        assertEquals(DigestPolicy.AlertState(4, 0, 0), DigestPolicy.decodeAlertState("{\"alertsThisHour\":4}"))
    }

    // D2: "What matters today" section — ranked items, or the honest nothing line ONLY
    // when local data was actually in scope; silence when nothing was.

    @Test fun `importance section lists ranked items with their reasons`() {
        val scored = listOf(
            MailImportanceScorer.Scored("Fee", "submit by tomorrow", "deadline word", 20, "gmail"),
            MailImportanceScorer.Scored("Clinic", "Today 3 PM", "today", 35, "calendar"),
        )
        val lines = DigestPolicy.importanceSection(scored, hadCandidates = true)
        assertEquals("What matters today:", lines[0])
        assertTrue(lines[1].contains("Fee") && lines[1].contains("deadline word"))
        assertTrue(lines[2].contains("Clinic") && lines[2].contains("today"))
        assertEquals(3, lines.size)
    }

    @Test fun `importance section with nothing scored but data in scope says so honestly`() {
        val lines = DigestPolicy.importanceSection(emptyList(), hadCandidates = true)
        // The section keeps its heading even on a quiet phone — honest, not padded.
        assertEquals("What matters today: ${DigestPolicy.NOTHING_IMPORTANT}", lines.single())
        assertTrue(lines.single().contains("(this phone)"))
    }

    @Test fun `importance section with nothing in scope emits nothing - silence is honest`() {
        assertTrue(DigestPolicy.importanceSection(emptyList(), hadCandidates = false).isEmpty())
    }

    // D3: "you wrote" section — commitments surfaced with a copy-ready prefilled command.

    @Test fun `commitments section is empty with no commitments`() {
        assertTrue(DigestPolicy.commitmentsSection(emptyList()).isEmpty())
    }

    @Test fun `commitments section carries the honest no-auto-save wording and the prefill command`() {
        val lines = DigestPolicy.commitmentsSection(listOf(
            CommitmentDetector.Commitment(
                text = "renew the insurance policy this week",
                phrase = "i will",
                source = "a note 'Errands'",
                prefillTitle = "renew the insurance policy this week",
            )))
        assertEquals("You wrote (nothing is set automatically):", lines[0])
        assertTrue(lines[1].contains("a note 'Errands'"))
        assertTrue(lines[1].contains("Remind me to renew the insurance policy this week"))
        assertTrue(lines[1].contains("review a reminder"))
    }
}
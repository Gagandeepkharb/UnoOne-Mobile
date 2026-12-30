package com.unoone.agent.assistant

import org.junit.Assert.*
import org.junit.Test

/**
 * Pure JVM battery for the D3 commitment detector: honest phrase matching over the
 * owner's own writing, a prefill title derived ONLY from their words, and key-word dedupe
 * so nothing already tracked as a reminder is resurfaced.
 */
class CommitmentDetectorTest {

    @Test fun `owner's committed phrasings are matched`() {
        for ((text, expected) in listOf(
            "i will renew the policy tomorrow" to "i will",
            "i'll drop the package at the post office" to "i'll",
            "need to submit the assignment" to "need to",
            "remember to water the plants" to "remember to",
            "todo: pay the lab fee" to "todo",
            "don't forget the doctor's appointment" to "don't forget",
            "submit the form by tomorrow" to "by tomorrow",
            "the deadline for the fee is friday" to "deadline",
            "pay the library fine, due by monday" to "due by",
        )) {
            assertEquals("mismatch for: $text", expected, CommitmentDetector.matchedPhrase(text))
        }
    }

    @Test fun `plain statements are never commitments`() {
        assertNull(CommitmentDetector.matchedPhrase("went to the market, bought vegetables"))
        assertNull(CommitmentDetector.matchedPhrase("the weather is nice today"))
    }

    @Test fun `prefill title strips only the phrase and stays the owner's words`() {
        assertEquals(
            "renew the insurance policy this week",
            CommitmentDetector.prefillTitle("i will renew the insurance policy this week"))
        assertEquals(
            "water the plants",
            CommitmentDetector.prefillTitle("remember to water the plants."))
        assertEquals(
            "pay the lab fee",
            CommitmentDetector.prefillTitle("todo: pay the lab fee"))
        assertEquals(
            "call the bank",
            CommitmentDetector.prefillTitle("don't forget to call the bank"))
    }

    @Test fun `non-commitment text has no prefill`() {
        assertEquals("", CommitmentDetector.prefillTitle("bought vegetables today"))
    }

    @Test fun `key-word overlap dedupes a commitment that already has a reminder`() {
        val reminderTitles = listOf("renew insurance policy", "call the bank")
        assertTrue(CommitmentDetector.isTracked("i will renew the insurance policy this week", reminderTitles))
        assertTrue(CommitmentDetector.isTracked("need to pay the electricity bill by tomorrow", listOf("pay electricity bill")))
        assertFalse(CommitmentDetector.isTracked("buy milk and vegetables", reminderTitles))
        assertFalse(CommitmentDetector.isTracked("i will buy milk", emptyList()))
    }

    @Test fun `single identical tokens count as tracked and unrelated single tokens do not`() {
        assertTrue(CommitmentDetector.isTracked("passport", listOf("passport")))
        assertFalse(CommitmentDetector.isTracked("passport", listOf("visa")))
    }

    @Test fun `resurface picks the newest unconfirmed commitments and caps them`() {
        val commitments = CommitmentDetector.resurface(
            notes = listOf(
                "Errands" to "Older note first. i will renew the insurance policy this week.",
                "Fee" to "need to pay the examination fee",
                "Diary" to "no commitment in this note at all",
            ),
            memories = listOf("Shopping" to "don't forget to buy a charger"),
            reminderTitles = emptyList(),
            max = 2,
        )
        assertEquals(2, commitments.size)
        assertEquals("renew the insurance policy this week", commitments[0].prefillTitle)
        assertEquals("a note 'Errands'", commitments[0].source)
        assertEquals("pay the examination fee", commitments[1].prefillTitle)
        assertTrue(commitments.none { it.text.contains("no commitment") })
    }

    @Test fun `resurface never creates rows - ask back is text only`() {
        val commitments = CommitmentDetector.resurface(
            notes = listOf("Errands" to "don't forget to book the service"),
            memories = emptyList(), reminderTitles = emptyList())
        val c = commitments.single()
        assertTrue(c.text.contains("book the service"))
        assertEquals("don't forget", c.phrase)
    }

    @Test fun `already tracked commitments are skipped, not nagged about`() {
        val commitments = CommitmentDetector.resurface(
            notes = listOf("Fee" to "i will pay the examination fee tomorrow"),
            memories = emptyList(),
            reminderTitles = listOf("pay examination fee"))
        assertTrue(commitments.isEmpty())
    }

    @Test fun `duplicate commitment sentences collapse to one row`() {
        val commitments = CommitmentDetector.resurface(
            notes = listOf(
                "Errands" to "i will renew the insurance policy this week",
                "Errands copy" to "i will renew the insurance policy this week",
            ),
            memories = emptyList(), reminderTitles = emptyList())
        assertEquals(1, commitments.size)
    }

    @Test fun `max zero and blank sources resurface nothing`() {
        assertTrue(CommitmentDetector.resurface(
            notes = listOf("n" to "i will renew everything"),
            memories = emptyList(), reminderTitles = emptyList(), max = 0).isEmpty())
        assertTrue(CommitmentDetector.resurface(
            notes = listOf("n" to "   "), memories = emptyList(), reminderTitles = emptyList()).isEmpty())
    }

    @Test fun `memories without a value are still surfaced from their key text`() {
        val commitments = CommitmentDetector.resurface(
            notes = emptyList(),
            memories = listOf("" to "need to fix the bicycle brake"),
            reminderTitles = emptyList())
        assertEquals("a memory on this phone", commitments.single().source)
        assertEquals("fix the bicycle brake", commitments.single().prefillTitle)
    }
}

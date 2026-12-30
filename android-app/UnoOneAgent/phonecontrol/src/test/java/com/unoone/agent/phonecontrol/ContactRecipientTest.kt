package com.unoone.agent.phonecontrol

import com.unoone.agent.core.model.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactRecipientTest {
    @Test fun unicodeAndSpacingAreCanonicalButSubstringsAndWildcardsAreNot() {
        val match = ContactRecipient("Éva Roy")
        match.consider(1, "E\u0301VA\u00a0  Roy")
        match.consider(1, "Éva Roy")
        assertEquals(Result.Success(1L), match.contact())
        assertTrue(!ContactRecipient("Ann").matches("Joanna"))
        assertTrue(!ContactRecipient("A_%").matches("Ann"))
    }

    @Test fun distinctContactsNeverMergeByDisplayName() {
        val match = ContactRecipient("Alex Roy")
        match.consider(2, "Alex Roy")
        match.consider(1, "alex roy")
        assertTrue(match.contact().isError)
    }

    @Test fun firstNameMustBeUniqueEvenWhenOneTitleIsExact() {
        val match = ContactRecipient("Alex")
        match.consider(2, "Alex Roy")
        assertEquals(Result.Success(2L), match.contact())
        match.consider(1, "Alex")
        assertTrue(match.contact().isError)
    }

    @Test fun collapseSyncedRowsButNotDifferentNumbers() {
        val numbers = ContactNumbers()
        numbers.consider("(202) 555-0123", "+12025550123")
        numbers.consider("+1 (202) 555-0123", null)
        assertEquals(Result.Success("+12025550123"), numbers.result())
        numbers.consider("+12025550124", null)
        assertTrue(numbers.result().isError)
    }

    @Test fun neverIgnoreAnUnverifiedAlternative() {
        for ((raw, normalized) in listOf("2025550123" to null, "+12025550123;42" to "+12025550123",
            "+12025550124" to "+12025550123", "Alex 12025550123" to null)) {
            val numbers = ContactNumbers()
            numbers.consider(raw, normalized)
            numbers.consider("+12025550123", null)
            assertTrue(numbers.result().isError)
        }
    }
}

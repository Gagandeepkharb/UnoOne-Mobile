package com.unoone.agent.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class BrainSelectionPolicyTest {
    private val e2b = BrainModelRegistry.GEMMA_4_E2B

    @Test fun `fresh install defaults to E2B`() {
        assertEquals(e2b, BrainSelectionPolicy.resolve(null, false))
    }

    @Test fun `legacy verified E4B install no longer selects the removed E4B profile`() {
        // Owner decision 2026-10-24: the legacy flag is retained but can no longer pick a
        // distinct profile; the resolved brain is always the E2B default.
        assertEquals(e2b, BrainSelectionPolicy.resolve(null, true))
    }

    @Test fun `persisted E4B selection resolves to the E2B default whether installed or missing`() {
        listOf(false, true).forEach {
            assertEquals(e2b, BrainSelectionPolicy.resolve("gemma-4-e4b", it))
        }
    }

    @Test fun `saved E2B remains selected even with a verified legacy E4B install`() {
        assertEquals(e2b, BrainSelectionPolicy.resolve(e2b.manifestId, true))
    }

    @Test fun `selection resolves idempotently across re-reads`() {
        val persistedChoice = BrainSelectionPolicy.resolve(e2b.manifestId, true)
        assertEquals(e2b, persistedChoice)
        assertEquals(e2b, BrainSelectionPolicy.resolve(persistedChoice.manifestId, true))
    }

    @Test fun `unknown saved selection uses registry default regardless of legacy flag`() {
        assertEquals(e2b, BrainSelectionPolicy.resolve("unknown", true))
    }
}
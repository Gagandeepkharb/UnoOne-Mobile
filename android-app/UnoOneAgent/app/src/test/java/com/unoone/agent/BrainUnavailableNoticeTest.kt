package com.unoone.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrainUnavailableNoticeTest {
    private fun notice(message: String?) = BrainUnavailableNotice.forFailure(
        message, "where is assam", blocked = false, blockReason = { "blocked" })

    @Test fun `every model-lease failure reads as a missing brain`() {
        BrainUnavailableNotice.UNAVAILABLE.forEach { message ->
            assertEquals("for $message", BrainUnavailableNotice.TITLE, notice(message)?.first)
        }
        // 2026-12-27 device run: this exact message leaked as "System Error" in Agent activity.
        assertEquals(BrainUnavailableNotice.TITLE, notice("Selection validation requires exact model owner")?.first)
    }

    @Test fun `unrelated failures stay generic`() {
        assertNull(notice("Something else entirely"))
        assertNull(notice(null))
    }

    @Test fun `a blocked request keeps its security wording`() {
        val blocked = BrainUnavailableNotice.forFailure(
            "Selection validation requires exact model owner", "type my password hunter2",
            blocked = true, blockReason = { "Security Block" })
        assertEquals("Security Block", blocked?.first)
    }
}

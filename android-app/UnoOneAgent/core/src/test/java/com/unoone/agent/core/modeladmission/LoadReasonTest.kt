package com.unoone.agent.core.modeladmission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LoadReasonTest {
    @Test fun `expired consent is owner language`() {
        val text = LoadReason.human("POLICY_EXPIRED")
        assertEquals(LoadReason.CONSENT_EXPIRED, text)
        assertFalse(text.contains("POLICY"))
        assertFalse(text.contains("admission"))
    }

    @Test fun `missing and changed approvals`() {
        assertEquals(LoadReason.CONSENT_MISSING, LoadReason.human("LOCAL_RISK_POLICY_REQUIRED"))
        assertEquals(LoadReason.PROFILE_CHANGED, LoadReason.human("POLICY_PROFILE_CHANGED"))
    }

    @Test fun `activation detail is translated`() {
        assertEquals(LoadReason.CONSENT_EXPIRED,
            LoadReason.humanDetail("Old bundle retained on disk; NOT_NEEDED; Fresh native admission denied — POLICY_EXPIRED"))
        assertEquals("MEMORY_PRESSURE", LoadReason.humanDetail("MEMORY_PRESSURE"))
    }

    @Test fun `blank stays blank`() {
        assertEquals("", LoadReason.human(null))
        assertEquals("", LoadReason.human(" "))
    }
}

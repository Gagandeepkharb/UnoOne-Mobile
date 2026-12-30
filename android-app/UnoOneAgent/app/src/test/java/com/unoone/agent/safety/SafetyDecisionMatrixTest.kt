package com.unoone.agent.safety

import com.unoone.agent.core.model.RiskLevel
import com.unoone.agent.safetyguard.SafetyGuard
import org.junit.Assert.*
import org.junit.Test

class SafetyDecisionMatrixTest {
    @Test fun everyPostureHasSameAuthorityFloorForegroundAndBackground() {
        for (posture in SecurityLevel.entries) for (background in listOf(false, true)) {
            assertEquals(SecurityDecision.BLOCK, posture.decision(RiskLevel.BLOCK, background))
            assertEquals(SecurityDecision.ALLOW, posture.decision(RiskLevel.DIRECT, background))
            for (risk in listOf(RiskLevel.CONFIRM, RiskLevel.STRONG_CONFIRM))
                assertEquals(if (background) SecurityDecision.FOREGROUND_REVIEW else SecurityDecision.CONFIRM,
                    posture.decision(risk, background))
        }
    }
    @Test fun inputEscalationOnImplementedDeleteHandlerCannotBypassOff() {
        val guard = SafetyGuard()
        val risk = maxOf(guard.classify("delete_notes"), guard.classifyFromInput("delete notes containing password"))
        assertEquals(RiskLevel.BLOCK, risk)
        assertEquals(SecurityDecision.BLOCK, SecurityLevel.OFF.decision(risk, true))
        assertEquals(SecurityDecision.BLOCK, SecurityLevel.OFF.decision(risk, false))
    }
}

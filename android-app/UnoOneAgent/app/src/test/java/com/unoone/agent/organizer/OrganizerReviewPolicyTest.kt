package com.unoone.agent.organizer

import com.unoone.agent.core.runtime.*
import org.junit.Assert.*
import org.junit.Test

class OrganizerReviewPolicyTest {
    @Test fun stopRevokesReviewEvenAfterReenable() {
        val enabled = AgentRuntimeGate.isEnabled()
        try {
            AgentRuntimeGate.setEnabled(true)
            val reviewed = GlobalTaskCancellation.generation
            OrganizerReviewPolicy.requireCurrent(reviewed)
            GlobalTaskCancellation.cancelAll()
            AgentRuntimeGate.setEnabled(false)
            AgentRuntimeGate.setEnabled(true)
            assertThrows(IllegalStateException::class.java) { OrganizerReviewPolicy.requireCurrent(reviewed) }
            OrganizerReviewPolicy.requireCurrent(GlobalTaskCancellation.generation)
        } finally { AgentRuntimeGate.setEnabled(enabled) }
    }
    @Test fun disabledAgentCannotCommitCurrentReview() {
        val enabled = AgentRuntimeGate.isEnabled()
        try {
            AgentRuntimeGate.setEnabled(false)
            assertThrows(IllegalStateException::class.java) { OrganizerReviewPolicy.requireCurrent(GlobalTaskCancellation.generation) }
        } finally { AgentRuntimeGate.setEnabled(enabled) }
    }
}

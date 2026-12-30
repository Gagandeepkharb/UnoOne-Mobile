package com.unoone.agent.organizer

import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation

/** Review generation comes from the dialog, never refreshed after queue/IO waits. */
internal object OrganizerReviewPolicy {
    fun requireCurrent(expectedGeneration: Long) {
        check(AgentRuntimeGate.isEnabled() && expectedGeneration == GlobalTaskCancellation.generation) {
            "Reminder review expired or UnoOne disabled; review again"
        }
    }
}

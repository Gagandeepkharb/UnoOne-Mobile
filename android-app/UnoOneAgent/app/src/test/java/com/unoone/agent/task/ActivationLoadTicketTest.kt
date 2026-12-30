package com.unoone.agent.task

import com.unoone.agent.core.model.BrainModelRegistry
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.task.ProcessTaskResources
import com.unoone.agent.core.task.TaskId
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ActivationLoadTicketTest {
    private val spec = BrainModelRegistry.GEMMA_4_E2B
    @Test fun candidateTicketIsExactSingleUseAndCannotBeInherited() = runBlocking {
        AgentRuntimeGate.setEnabled(true)
        ProcessTaskResources.model.withLease(TaskId("candidate"), {}) {
            val generation = GlobalTaskCancellation.generation
            val ticket = ActivationLoadTicket.capture("/sealed/candidate", spec, generation) { }
            try { ticket.checkCurrent("/other", spec); fail("path substitution") }
            catch (_: IllegalStateException) { }
            try { ticket.checkCurrent("/sealed/candidate", BrainModelRegistry.GUI_OWL_1_5_4B_INSTRUCT); fail("profile substitution") }
            catch (_: IllegalStateException) { }
            supervisorScope {
                assertTrue(async { runCatching { ticket.consume("/sealed/candidate", spec) }.isFailure }.await())
            }
            ticket.consume("/sealed/candidate", spec)
            try { ticket.consume("/sealed/candidate", spec); fail("replay") }
            catch (_: IllegalStateException) { }
        }
    }
    @Test fun StopAndSelectionChangesInvalidateCandidateTicketButStillAllowClose() = runBlocking {
        AgentRuntimeGate.setEnabled(true)
        var selected = true
        ProcessTaskResources.model.withLease(TaskId("candidate-revoked"), {}) {
            val ticket = ActivationLoadTicket.capture("/sealed/candidate", spec, GlobalTaskCancellation.generation) {
                check(selected)
            }
            selected = false
            try { ticket.checkCurrent("/sealed/candidate", spec); fail("selection revocation") }
            catch (_: IllegalStateException) { }
            selected = true
            GlobalTaskCancellation.cancelAll()
            try { ticket.consume("/sealed/candidate", spec); fail("global generation revocation") }
            catch (_: IllegalStateException) { }
            var closed = false
            ModelTransitions.close { closed = true }
            assertTrue(closed)
        }
    }
    @Test fun candidateWithoutTransactionLeaseCannotAcquireActivationPurpose() = runBlocking {
        AgentRuntimeGate.setEnabled(true)
        try {
            ActivationLoadTicket.capture("/sealed/candidate", spec, GlobalTaskCancellation.generation) { }
            fail("missing transaction lease")
        } catch (_: IllegalArgumentException) { }
    }
}

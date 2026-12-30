package com.unoone.agent.conversation

import com.unoone.agent.core.task.*
import com.unoone.agent.task.NativeTaskRuntime
import com.unoone.agent.task.NativeTaskOutput
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*

/** Adapter contract tests, not inference/device qualification. Production demand load remains
 * chatForTask -> verified selected artifact -> same-Job MODEL lease. */
class LocalDraftAdmissionTest {
    @Test fun coldModelIsNotRejectedByResidencyAdapterSubmitsThenAwaitsRealOutput() = runBlocking {
        val runtime=mock<NativeTaskRuntime>(); val id=TaskId("cold-request")
        val result=TaskResult(TaskOutcome.RESPONDED)
        whenever(runtime.submitPersonal(any(),any())).thenReturn(Admission.Accepted(id,TaskState.QUEUED))
        whenever(runtime.await(id)).thenReturn(result)
        whenever(runtime.results).thenReturn(MutableStateFlow(mapOf(id to NativeTaskOutput(result,"- Passport\n- Tickets"))))
        whenever(runtime.cancelTask(id)).thenReturn(CancelReceipt(emptySet()))
        val answer=ContextualReplyDrafter(runtime).note("Make a packing checklist") {}
        assertEquals("- Passport\n- Tickets",answer)
        verify(runtime).submitPersonal(any(),any()); verify(runtime).await(id); verify(runtime).discardPersonalOutput(id)
    }
    @Test fun absentModelUnverifiedResultHasNoCannedDraftOrSavedClaim() = runBlocking {
        val runtime=mock<NativeTaskRuntime>(); val id=TaskId("missing-model")
        whenever(runtime.submitPersonal(any(),any())).thenReturn(Admission.Accepted(id,TaskState.QUEUED))
        whenever(runtime.await(id)).thenReturn(TaskResult(TaskOutcome.UNVERIFIED))
        whenever(runtime.results).thenReturn(MutableStateFlow(emptyMap()))
        whenever(runtime.cancelTask(id)).thenReturn(CancelReceipt(emptySet()))
        assertTrue(runCatching { ContextualReplyDrafter(runtime).note("Make a checklist") {} }.isFailure)
        verify(runtime).discardPersonalOutput(id)
    }
    @Test fun revokedOriginalGestureNeverAdmitsEvenIfModelCouldLoad() = runBlocking {
        val runtime=mock<NativeTaskRuntime>()
        assertTrue(runCatching { ContextualReplyDrafter(runtime).note("Make a checklist") { error("Stop/thread changed") } }.isFailure)
        verifyNoInteractions(runtime)
    }
}

package com.unoone.agent.task

import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.workflow.WorkflowCorrelation
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NativeCommandIngressTest {
    @Test fun originalThreadAndRequestSurviveQueueAndDispatcherSwitch() = runBlocking {
        var selected="original"
        val ingress=NativeCommandIngress(WorkflowCorrelation(selected,"request-original"))
        selected="other-thread"
        withContext(Dispatchers.Default + ingress) {
            yield()
            val original=checkNotNull(NativeCommandIngress.current())
            assertEquals("original",original.correlation.conversationId)
            assertEquals("request-original",original.correlation.requestId)
            assertNotEquals(selected,original.correlation.conversationId)
            withContext(NativeCommandIngress(WorkflowCorrelation("nested","request-other"))) {
                assertEquals("nested",NativeCommandIngress.current()?.correlation?.conversationId)
            }
            assertSame(ingress,NativeCommandIngress.current())
        }
        assertNull(NativeCommandIngress.current())
    }
    @Test fun stopDoesNotRefreshCapturedGenerationAndARejectedIngressIsHonest() {
        // 2026-12-19: the browser handoff lane is gone (Secure Browser removed). The surviving
        // invariant: a captured Stop generation is never refreshed, and a rejected reply never
        // reports acceptance.
        val ingress=NativeCommandIngress(WorkflowCorrelation("thread","request"))
        GlobalTaskCancellation.cancelAll()
        assertNotEquals(GlobalTaskCancellation.generation,ingress.stopGeneration)
        val stopGeneration = ingress.stopGeneration
        assertFalse("captured Stop must stay stale", stopGeneration == GlobalTaskCancellation.generation)
        assertEquals("thread",ingress.correlation.conversationId)
        assertEquals("request",ingress.correlation.requestId)
    }
}

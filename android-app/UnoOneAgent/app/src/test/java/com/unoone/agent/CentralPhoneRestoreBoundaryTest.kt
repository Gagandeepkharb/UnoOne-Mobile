package com.unoone.agent

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.model.*
import com.unoone.agent.core.runtime.*
import com.unoone.agent.core.task.ProcessTaskResources
import com.unoone.agent.localbrain.LocalBrain
import com.unoone.agent.modelmanager.ModelManager
import com.unoone.agent.task.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Closeable

/** Real AgentOrchestrator boundary + ModelTransitions + production restoration capability.
 * Only verified-asset acquisition/admission and native allocator are test-owned, no weights.
 * Unlike browser release mocks, loadLlmModelUnderLease is NEVER replaced here. */
@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,manifest=Config.NONE,sdk=[28])
class CentralPhoneRestoreBoundaryTest {
    private fun exercise(stopAtAllocation: Boolean) = runBlocking {
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        val spec=BrainModelRegistry.GEMMA_4_E2B
        val path="/fixture/previous/model.litertlm"
        val owner="central-restore-test"
        var closed=0; var allocations=0; var published=false; var snapshotClosed=false
        val read=ModelArtifactLeases.read(spec.manifestId)
        val snapshot=VerifiedModelAsset(path,spec,null,Closeable { closed++; read.close() })
        var resident: VerifiedModelAsset?=null
        val settings=Mockito.withSettings().defaultAnswer { invocation ->
            when(invocation.method.name) {
                "beforeNativeLoad" -> null
                "acquireVerifiedModelAsset" -> snapshot.retain()
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        val nativeSettings=Mockito.withSettings().defaultAnswer { invocation ->
            when(invocation.method.name) {
                "loadModel" -> {
                    @Suppress("UNCHECKED_CAST")
                    val beforeAllocate=invocation.arguments[6] as ()->Unit
                    @Suppress("UNCHECKED_CAST")
                    val beforePublish=invocation.arguments[4] as suspend ()->Unit
                    if(stopAtAllocation) GlobalTaskCancellation.cancelAll()
                    beforeAllocate() // the real central native guard, not a replacement guard
                    allocations++
                    resident=(invocation.arguments[5] as VerifiedModelAsset).retain()
                    runBlocking { beforePublish() }
                    published=true
                    Result.Success(Unit)
                }
                "residentIdentity" -> if(published) LocalBrain.ResidentIdentity(path,spec,"CPU") else null
                "unloadModel" -> { resident?.close(); resident=null; published=false; true }
                "isModelResident" -> resident!=null
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        try {
            assertTrue(ExclusiveBrainLeaseState.acquire(owner))
            Mockito.mockConstruction(ModelManager::class.java,settings).use {
                Mockito.mockConstruction(LocalBrain::class.java,nativeSettings).use {
                    val orchestrator=AgentOrchestrator(ApplicationProvider.getApplicationContext(),mock(),mock(),mock(),mock())
                    ModelTransitions.run {
                        val auth=PhoneModelRestoreAuthorization.capture()
                        val schedulingJob=currentCoroutineContext()[Job]
                        withContext(NonCancellable) {
                            assertNotSame(schedulingJob,currentCoroutineContext()[Job])
                            assertTrue(runCatching { ProcessTaskResources.model.currentLease() }.isFailure)
                            val result=runCatching { orchestrator.loadLlmModelUnderLease(path,spec,auth) }
                            if(stopAtAllocation) assertTrue(result.isFailure)
                            else assertTrue(result.getOrThrow() is Result.Success)
                        }
                    }
                    if(stopAtAllocation) { assertEquals(0,allocations); assertFalse(published) }
                    else {
                        assertEquals(1,allocations); assertTrue(published)
                        assertEquals(path,orchestrator.loadedBrainPath()) // central publication completed
                    }
                    snapshot.close(); snapshotClosed=true
                    if(!stopAtAllocation) {
                        assertEquals(0,closed) // snapshot -> allocator ownership transfer before release
                        assertTrue(runCatching { ModelArtifactLeases.write(spec.manifestId) }.isFailure)
                    }
                    resident?.close(); resident=null
                    assertEquals(1,closed)
                    ModelArtifactLeases.write(spec.manifestId).close()
                }
            }
        } finally {
            try { resident?.close(); if(!snapshotClosed) snapshot.close() }
            finally { ExclusiveBrainLeaseState.release(owner); AgentRuntimeGate.setEnabled(enabled) }
        }
    }
    @Test fun explicitRestoreCrossesNonCancellableThroughRealCentralBoundaryAndTransfersPin() = exercise(false)
    @Test fun stopAtNativeAllocationStillRevokesExplicitRestoration() = exercise(true)
    @Test fun restorationCannotOutliveOriginalSchedulingLease() = runBlocking {
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        assertTrue(ExclusiveBrainLeaseState.acquire("expired-restore-test"))
        try {
            val auth=ModelTransitions.run { PhoneModelRestoreAuthorization.capture() }
            withContext(NonCancellable) { assertTrue(runCatching { auth.checkActive() }.isFailure) }
        } finally { ExclusiveBrainLeaseState.release("expired-restore-test"); AgentRuntimeGate.setEnabled(enabled) }
    }
}

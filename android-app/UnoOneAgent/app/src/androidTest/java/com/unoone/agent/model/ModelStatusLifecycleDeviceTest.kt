package com.unoone.agent.model

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.unoone.agent.MainActivity
import com.unoone.agent.core.task.ModelSelectionState
import com.unoone.agent.core.task.NativeModelLoadBoundary
import com.unoone.agent.core.task.ProcessTaskResources
import com.unoone.agent.core.task.TaskId
import com.unoone.agent.ui.viewmodel.ModelStatusViewModel
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** MainActivity recreation + its actual ModelStatusViewModel scope, with fake path/native work.
 * Requires a provisioned test installation with a healthy app database; not run in host probes.
 */
@RunWith(AndroidJUnit4::class)
class ModelStatusLifecycleDeviceTest {
    @Test fun recreateRetainsOwnerAndStaleAInThatScopeCannotAllocateAfterB() = runBlocking {
        withTimeout(15_000) {
            val selection = ModelSelectionState<String>()
            val oldA = selection.resolve { "A" }
            val pathStarted = CompletableDeferred<Unit>()
            val verifiedPath = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Boolean>()
            var allocations = 0
            var receipts = 0
            lateinit var original: ModelStatusViewModel
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    // Existing ViewModelProvider entry MUST be present; default factory cannot
                    // construct this class, so an orphan constructor in MainActivity fails here.
                    original = ViewModelProvider(activity)[ModelStatusViewModel::class.java]
                    original.viewModelScope.launch {
                        pathStarted.complete(Unit)
                        verifiedPath.await() // same seam as verification before ordinary load admission
                        try {
                            ProcessTaskResources.model.withLease(TaskId("old-explicit-A"), {}) {
                                NativeModelLoadBoundary.run<Boolean>(
                                    { selection.checkCurrent(oldA) }, { allocations++; true },
                                    { it }, { receipts++ }, { true })
                            }
                            finished.complete(false)
                        } catch (_: IllegalStateException) { finished.complete(true) }
                    }
                }
                pathStarted.await()
                scenario.recreate()
                scenario.onActivity { activity ->
                    assertSame(original, ViewModelProvider(activity)[ModelStatusViewModel::class.java])
                }
                selection.replace("B", {}, {}, {}, {})
                verifiedPath.complete(Unit)
                assertTrue(finished.await())
                assertEquals(0, allocations)
                assertEquals(0, receipts)
                assertTrue(original.viewModelScope.coroutineContext[Job]!!.isActive)
            } finally { scenario.close() }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertFalse(original.viewModelScope.coroutineContext[Job]!!.isActive)
        }
    }
}

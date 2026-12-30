package com.unoone.agent.localbrain

import com.unoone.agent.core.task.NativeModelLoadBoundary
import com.unoone.agent.core.task.ProcessTaskResources
import com.unoone.agent.core.task.TaskId
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NativeCandidateInitializerTest {
    @Test fun cancellationDuringBlockingConstructionAndInitializationNeverPublishesCandidate() = runBlocking {
        for (blockConstruction in listOf(true, false)) {
            withTimeout(5_000) {
                val entered = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)
                val candidate = Any()
                var resident = false
                var closes = 0
                var published = false
                var boundaryCleanup = false
                val owner = TaskId("gemma-candidate-$blockConstruction")
                val job = launch {
                    ProcessTaskResources.model.withLease(owner, {}) {
                        NativeModelLoadBoundary.run<Boolean>(
                            { requireNotNull(ProcessTaskResources.model.currentLease()) },
                            {
                                withContext(Dispatchers.IO) {
                                    NativeCandidateInitializer.create(
                                        construct = {
                                            resident = true
                                            if (blockConstruction) { entered.complete(Unit); check(release.await(3, TimeUnit.SECONDS)) }
                                            candidate
                                        },
                                        initialize = {
                                            if (!blockConstruction) { entered.complete(Unit); check(release.await(3, TimeUnit.SECONDS)) }
                                        },
                                        closeRejected = { assertSame(candidate, it); closes++; resident = false },
                                        retainUnclosed = { fail("close should acknowledge") })
                                }
                                true
                            }, { it }, { published = true },
                            {
                                ProcessTaskResources.model.withCleanupLease(owner) {
                                    boundaryCleanup = true
                                    assertFalse(resident) // local candidate already disposed, no second native close
                                    true
                                }
                            })
                    }
                }
                entered.await()
                job.cancel()
                release.countDown()
                job.join()
                assertEquals(1, closes)
                assertTrue(boundaryCleanup)
                assertFalse(published)
                assertFalse(resident)
            }
        }
    }

    @Test fun unacknowledgedCandidateCloseRetainsCandidateAndCancellationCause() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val candidate = Any()
            var retained: Any? = null
            var closes = 0
            var observed: Throwable? = null
            val job = launch(Dispatchers.IO) {
                try {
                    NativeCandidateInitializer.create(
                        { candidate }, { entered.complete(Unit); check(release.await(3, TimeUnit.SECONDS)) },
                        { closes++; error("uncertain native close") }, { retained = it })
                } catch (failure: Throwable) { observed = failure; throw failure }
            }
            entered.await()
            job.cancel()
            release.countDown()
            job.join()
            assertSame(candidate, retained)
            assertEquals(1, closes)
            assertTrue(observed is CancellationException)
            assertEquals("uncertain native close", observed!!.suppressed.single().message)
        }
    }
}

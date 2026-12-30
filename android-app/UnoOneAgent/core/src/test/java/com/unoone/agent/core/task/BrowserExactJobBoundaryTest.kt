package com.unoone.agent.core.task

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Dispatcher hops belong outside lease acquisition. Read timeouts never confer effect authority. */
class BrowserExactJobBoundaryTest {
    @Test fun switchThenAcquireReturnsToExactOwnerAfterTimedReadButChildCannotDispatch() = runBlocking {
        val ui = TaskResourceArbiter(false)
        val owner = TaskId("recipe-owner")
        var effects = 0
        withContext(Dispatchers.Default) { // production worker switches to Main here
            ui.withLease(owner, {}) {
                val leaseJob = currentCoroutineContext()[Job]
                assertEquals(owner, ui.currentLease()?.owner)
                val observed = withTimeoutOrNull(1000) { yield(); "read-only page claims" }
                assertNotNull(observed)
                assertSame(leaseJob, currentCoroutineContext()[Job])
                assertEquals(owner, ui.currentLease()?.owner)
                supervisorScope {
                    val child = async {
                        try { ui.currentLease(); effects++; false }
                        catch (_: IllegalArgumentException) { true }
                    }
                    assertTrue(child.await())
                }
                assertEquals(0, effects)
                assertEquals(owner, ui.currentLease()?.owner)
                effects++ // native WAL/effect can occur only after this owner's lease check
            }
        }
        assertEquals(1, effects)
        assertNull(ui.owner())
    }

    @Test fun acquiringBeforeDispatcherHopDoesNotGrantAuthorityAndCancellationReleasesMutex() = runBlocking {
        val ui = TaskResourceArbiter(false)
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            ui.withLease(TaskId("owner"), {}) {
                withContext(Dispatchers.Default) {
                    try { ui.currentLease(); fail("dispatcher child must not inherit lease authority") }
                    catch (_: IllegalArgumentException) { }
                }
                assertNotNull(ui.currentLease())
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await(); job.cancelAndJoin()
        ui.withLease(TaskId("competitor"), {}) { assertEquals(TaskId("competitor"), ui.currentLease()?.owner) }
        assertNull(ui.owner())
    }
}

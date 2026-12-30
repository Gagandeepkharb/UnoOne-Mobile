package com.unoone.agent.core.task

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TaskResourceCleanupTest {
    @Test fun cancelledOwnerClosesNonCancellablyWithoutReleasingExclusionOrWorkAuthority() = runBlocking {
        val model = TaskResourceArbiter(true)
        val owner = TaskId("cancelled-owner")
        val entered = CompletableDeferred<Unit>()
        val closing = CompletableDeferred<Unit>()
        val closeAck = CompletableDeferred<Unit>()
        val competing = CompletableDeferred<Unit>()
        var revoked = false
        var closed = false
        val task = launch {
            model.withLease(owner, { check(!revoked) }) {
                try { entered.complete(Unit); awaitCancellation() }
                finally {
                    model.withCleanupLease(owner) {
                        assertTrue(currentCoroutineContext().isActive)
                        assertEquals(owner, model.owner())
                        try { model.currentLease(); fail("cleanup cannot authorize inference") }
                        catch (_: IllegalStateException) { }
                        try { model.withLease(owner, {}) {}; fail("cleanup cannot authorize load") }
                        catch (_: IllegalStateException) { }
                        closing.complete(Unit)
                        closeAck.await()
                        closed = true
                    }
                }
            }
        }
        entered.await()
        revoked = true
        assertTrue(model.cancelOwner(owner))
        closing.await()
        val other = launch { model.withLease(TaskId("next"), {}) { competing.complete(Unit) } }
        yield()
        assertFalse(competing.isCompleted)
        closeAck.complete(Unit)
        task.join(); other.join()
        assertTrue(closed)
        assertTrue(competing.isCompleted)
        assertNull(model.owner())
    }

    @Test fun inheritedChildCannotCaptureCleanupEvenWhenNormalLeaseIsRevoked() = runBlocking {
        val model = TaskResourceArbiter(true)
        val owner = TaskId("parent")
        var revoked = false
        model.withLease(owner, { check(!revoked) }) {
            revoked = true
            withContext(NonCancellable) {
                try { model.withCleanupLease(owner) {}; fail("child Job must not capture cleanup") }
                catch (_: IllegalArgumentException) { }
            }
            // Exact original coroutine is allowed to close after validity revocation.
            model.withCleanupLease(owner) { assertEquals(owner, model.owner()) }
        }
    }

    @Test fun cleanupFailureDoesNotResurrectLeaseAndIndependentCleanupCanRetry() = runBlocking {
        val model = TaskResourceArbiter(true)
        var captured: TaskResourceArbiter.Lease? = null
        try {
            model.withLease(TaskId("failed-close"), {}) { lease ->
                captured = lease
                model.withCleanupLease(lease.owner) { throw IllegalStateException("close unacknowledged") }
            }
            fail("close refusal must propagate")
        } catch (_: IllegalStateException) { }
        assertNull(model.owner())
        try { captured!!.checkActive(); fail("released lease cannot be revived") }
        catch (_: IllegalStateException) { }
        model.withCleanupLease(TaskId("retry-close")) { assertNotNull(model.owner()) }
        assertNull(model.owner())
        // Native quarantine/close acknowledgement remains the allocator's separate responsibility.
    }
}

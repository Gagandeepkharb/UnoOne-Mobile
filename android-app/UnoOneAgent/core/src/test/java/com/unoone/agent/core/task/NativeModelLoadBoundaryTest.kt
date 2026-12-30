package com.unoone.agent.core.task

import com.unoone.agent.core.model.E4bRuntimeGate
import com.unoone.agent.core.model.E4bRuntimeCoordinator
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/** Uses the exact production boundary and both real arbiters, not a copied locking algorithm.
 * The blocking native call is a fake; these are NOT JNI/device qualification tests.
 */
class NativeModelLoadBoundaryTest {
    private class ReturnGate : CoroutineDispatcher(), AutoCloseable {
        private val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val intercept = AtomicBoolean()
        val queued = CompletableDeferred<Unit>()
        private var pending: Pair<CoroutineContext, Runnable>? = null
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (intercept.compareAndSet(true, false)) {
                pending = context to block
                queued.complete(Unit)
            } else thread.dispatch(context, block)
        }
        suspend fun awaitOwnerSuspended() {
            // Native publication alone does NOT prove withContext suspended its caller:
            // fast IO completion can win its decision CAS and return without dispatch.
            // A FIFO turn after the owner's runnable proves that runnable unwound first.
            val drained = CompletableDeferred<Unit>()
            thread.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable { drained.complete(Unit) })
            drained.await()
        }
        fun release() { val p = checkNotNull(pending); pending = null; thread.dispatch(p.first, p.second) }
        override fun close() = thread.close()
    }

    @Test fun cancelledPublishedNativeReturnHopClosesBeforeCompetingLoadForEveryAdapter() = runBlocking {
        for (adapter in listOf("Gemma", "Qwen", "Owl")) exerciseReturnHop(adapter, false)
    }

    @Test fun failedCloseQuarantinesAndRejectsAllCompetingAllocationsForEveryAdapter() = runBlocking {
        for (adapter in listOf("Gemma", "Qwen", "Owl")) exerciseReturnHop(adapter, true)
    }

    private suspend fun exerciseReturnHop(adapter: String, refuseClose: Boolean) = coroutineScope {
        withTimeout(5_000) {
            val model = TaskResourceArbiter(true)
            val native = E4bRuntimeGate()
            val holder = Any()
            val owner = TaskId(adapter)
            val nativePublished = CompletableDeferred<Unit>()
            val nativeReturn = CountDownLatch(1)
            val closing = CompletableDeferred<Unit>()
            val closeAck = CompletableDeferred<Unit>()
            val competitorEntered = CompletableDeferred<Unit>()
            var resident = false
            var identity: String? = null
            var receipt = false
            var closeCalls = 0
            ReturnGate().use { dispatch ->
                val task = launch(dispatch) {
                    model.withLease(owner, {}) {
                        NativeModelLoadBoundary.run<Boolean>(
                            checkAuthority = { requireNotNull(model.currentLease()).checkActive() },
                            load = {
                                withContext(Dispatchers.IO) {
                                    native.operationMutex.withLock {
                                        check(native.claimAllocation(holder, E4bRuntimeCoordinator.PHONE_OWNER, E4bRuntimeCoordinator.PHONE_OWNER))
                                        resident = true // adapter published, but IO hasn't returned to owner
                                        nativePublished.complete(Unit)
                                        check(nativeReturn.await(3, TimeUnit.SECONDS))
                                        true
                                    }
                                }
                            }, succeeded = { it }, publish = { identity = "/$adapter/exact|spec|CPU"; receipt = true },
                            close = {
                                model.withCleanupLease(owner) {
                                    closeCalls++
                                    identity = null
                                    closing.complete(Unit)
                                    closeAck.await()
                                    native.operationMutex.withLock {
                                        if (refuseClose) { native.quarantine(holder); false }
                                        else { resident = false; native.acknowledgeClosed(holder); true }
                                    }
                                }
                            })
                    }
                }
                nativePublished.await()
                dispatch.awaitOwnerSuspended()
                dispatch.intercept.set(true)
                nativeReturn.countDown()
                dispatch.queued.await() // cancellation specifically DURING return dispatch, not in JNI
                task.cancel()
                dispatch.release()
                closing.await()
                val competitor = launch(start = CoroutineStart.UNDISPATCHED) {
                    model.withLease(TaskId("competitor"), {}) {
                        competitorEntered.complete(Unit)
                        native.operationMutex.withLock {
                            assertEquals(!refuseClose, native.canReplaceAllocation(Any(), E4bRuntimeCoordinator.PHONE_OWNER))
                            assertEquals(!refuseClose, native.canReplaceAllocation(holder, E4bRuntimeCoordinator.PHONE_OWNER))
                        }
                    }
                }
                assertFalse(competitorEntered.isCompleted)
                closeAck.complete(Unit)
                joinAll(task, competitor)
                assertTrue(task.isCancelled)
                assertEquals(1, closeCalls)
                assertEquals(refuseClose, resident)
                assertNull(identity)
                assertFalse(receipt)
            }
        }
    }

    @Test fun authorityRevokedAfterNativeReturnClosesRatherThanPublishingIdentity() = runBlocking {
        val model = TaskResourceArbiter(true)
        val owner = TaskId("revocation")
        var valid = true
        var resident = false
        var published = false
        var closed = false
        model.withLease(owner, {}) {
            try {
                NativeModelLoadBoundary.run<Boolean>(
                    { requireNotNull(model.currentLease()); check(valid) },
                    { resident = true; valid = false; true }, { it }, { published = true },
                    { model.withCleanupLease(owner) { resident = false; closed = true; true } })
                fail("revoked owner published")
            } catch (_: IllegalStateException) { }
        }
        assertTrue(closed)
        assertFalse(resident)
        assertFalse(published)
    }

    @Test fun unsuccessfulCloseIsAttemptedOnceAndDoesNotBecomeSuccess() = runBlocking {
        var closeCalls = 0
        try {
            NativeModelLoadBoundary.run<Boolean>({}, { false }, { it }, { fail("failure published") }, { closeCalls++; false })
            fail("unacknowledged close became success")
        } catch (_: IllegalStateException) { }
        assertEquals(1, closeCalls)
    }
}

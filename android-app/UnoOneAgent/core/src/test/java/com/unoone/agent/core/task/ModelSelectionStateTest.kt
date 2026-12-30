package com.unoone.agent.core.task

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Real arbiter + the selection seam used by Application and demand-load. No timing sleeps. */
class ModelSelectionStateTest {
    @Test fun demandOwnerCanResolveWhileSelectionWaitsForModel() = runBlocking {
        withTimeout(5_000) {
            val model = TaskResourceArbiter(true)
            val state = ModelSelectionState<String>(model)
            state.resolve { "A" }
            val owned = CompletableDeferred<Unit>()
            val selecting = CompletableDeferred<Unit>()
            val resolved = CompletableDeferred<Unit>()
            val task = launch {
                model.withLease(TaskId("demand"), {}) {
                    owned.complete(Unit)
                    selecting.await()
                    val selection = state.resolve { error("already initialized") }
                    state.checkCurrent(selection)
                    assertEquals("A", selection.spec)
                    resolved.complete(Unit)
                }
            }
            owned.await()
            val select = launch {
                state.replace("B", { selecting.complete(Unit) }, {},
                    { assertTrue(resolved.isCompleted) }, {})
            }
            joinAll(task, select)
            assertEquals("B", state.current()!!.spec)
        }
    }

    @Test fun cancelledQueuedLoadCanAcquireCleanupBeforeSelectionAcquiresModel() = runBlocking {
        withTimeout(5_000) {
            val model = TaskResourceArbiter(true)
            val state = ModelSelectionState<String>(model)
            state.resolve { "A" }
            val holding = CompletableDeferred<Unit>()
            val selectStarted = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            val owner = launch {
                model.withLease(TaskId("demand"), {}) {
                    holding.complete(Unit)
                    selectStarted.await()
                    state.checkCurrent(state.resolve { error("initialized") })
                }
            }
            holding.await()
            val queued = launch(start = CoroutineStart.UNDISPATCHED) {
                try { model.withLease(TaskId("queued-load"), {}) { fail("cancelled queued load allocated") } }
                finally { model.withCleanupLease(TaskId("queued-load")) { closed.complete(Unit) } }
            }
            val select = launch {
                state.replace("B", { selectStarted.complete(Unit); queued.cancelAndJoin() }, {},
                    { assertTrue(closed.isCompleted) }, {})
            }
            joinAll(owner, queued, select)
            assertEquals("B", state.current()!!.spec)
        }
    }

    @Test fun staleExplicitLoadCannotAllocateAcrossCloseAckPublicationGapOrABA() = runBlocking {
        withTimeout(5_000) {
            val model = TaskResourceArbiter(true)
            val state = ModelSelectionState<String>(model)
            val oldA = state.resolve { "A" } // captured before slow path verification
            val closeAck = CompletableDeferred<Unit>()
            val publish = CompletableDeferred<Unit>()
            val allocation = CompletableDeferred<Unit>()
            var receipts = 0
            val select = launch {
                state.replace("B", {}, {}, { closeAck.complete(Unit); publish.await() }, {})
            }
            closeAck.await()
            val oldLoad = async(start = CoroutineStart.UNDISPATCHED) {
                try {
                    model.withLease(TaskId("old-screen-A"), {}) {
                        NativeModelLoadBoundary.run<Boolean>(
                            { state.checkCurrent(oldA) },
                            { allocation.complete(Unit); true }, { it }, { receipts++ }, { true })
                    }
                    false
                } catch (_: IllegalStateException) { true }
            }
            assertFalse(allocation.isCompleted)
            publish.complete(Unit)
            select.join()
            assertTrue(oldLoad.await())
            assertFalse(allocation.isCompleted)
            assertEquals(0, receipts)
            state.replace("A", {}, {}, {}, {})
            model.withLease(TaskId("ABA"), {}) {
                try { state.checkCurrent(oldA); fail("ABA revived stale epoch") }
                catch (_: IllegalStateException) { }
                state.checkCurrent(state.capture("A"))
            }
        }
    }

    @Test fun failedCloseDoesNotPublishNewSelection() = runBlocking {
        val model = TaskResourceArbiter(true)
        val state = ModelSelectionState<String>(model)
        val old = state.resolve { "A" }
        var persisted = false
        try {
            state.replace("B", {}, {}, { error("close not acknowledged") }, { persisted = true })
            fail("must fail closed")
        } catch (_: IllegalStateException) { }
        assertSame(old, state.current())
        assertFalse(persisted)
    }

    @Test fun failedPreferenceCommitRestoresExactOldValueUnderSameOwner() = runBlocking {
        for (previous in listOf<String?>(null, "A")) {
            for (throws in listOf(false, true)) exercisePreferenceFailure(previous, throws, "ok")
        }
    }

    @Test fun failedOrMismatchedRestorationBlocksCachedAndDirectPreferenceLoads() = runBlocking {
        for (previous in listOf<String?>(null, "A")) {
            for (throws in listOf(false, true)) {
                for (restore in listOf("false", "throw", "mismatch")) {
                    exercisePreferenceFailure(previous, throws, restore)
                }
            }
        }
    }

    private suspend fun exercisePreferenceFailure(previous: String?, throws: Boolean, restore: String) {
        val model = TaskResourceArbiter(true)
        val state = ModelSelectionState<String>(model)
        val old = state.resolve { "A" }
        var memory = previous
        var disk = previous
        var writes = 0
        var exactOwner: TaskId? = null
        var exactThread: Thread? = null
        // This is the production seam used by PreferencesManager, not a fake transaction.
        val persistence = ModelSelectionPersistence(read = { memory }, commit = { value ->
            assertNotNull(exactOwner)
            assertEquals(exactOwner, model.owner())
            assertSame(exactThread, Thread.currentThread())
            writes++
            memory = value // Android may mutate its memory map BEFORE a failed disk commit.
            when {
                writes == 1 -> {
                    if (throws) throw java.io.IOException("disk commit threw after memory mutation")
                    false
                }
                restore == "false" -> false
                restore == "throw" -> throw java.io.IOException("restore failed")
                restore == "mismatch" -> { memory = "wrong"; true }
                else -> { disk = value; true }
            }
        })
        try {
            state.replace("B", {}, {}, {
                exactOwner = requireNotNull(model.currentLease()).owner
                exactThread = Thread.currentThread()
            }, { persistence.set(it) })
            fail("failed commit must not publish success")
        } catch (failure: ModelSelectionPersistenceException) {
            assertEquals(restore == "ok", failure.restored)
            if (restore != "ok") assertEquals(1, failure.cause!!.suppressed.size)
        }
        assertEquals(2, writes)
        assertNull(model.owner())
        if (restore == "ok") {
            assertSame(old, state.current())
            assertEquals(previous, persistence.current())
            assertEquals(previous, memory)
            assertEquals(previous, disk)
            model.withLease(TaskId("restored-load"), {}) { state.checkCurrent(old) }
        } else {
            expectUncertain { state.current() }
            expectUncertain { state.capture("A") }
            expectUncertain { persistence.current() }
            expectUncertain { persistence.set("C") }
            try { state.resolve { fail("must not reinitialize uncertain selection"); "C" }; fail("resolved uncertain") }
            catch (_: IllegalStateException) { }
            var allocations = 0
            model.withLease(TaskId("stale-load"), {}) {
                try {
                    NativeModelLoadBoundary.run<Boolean>({ state.checkCurrent(old) },
                        { allocations++; true }, { it }, { fail("uncertain identity published") }, { true })
                    fail("uncertain load succeeded")
                } catch (_: IllegalStateException) { }
            }
            assertEquals(0, allocations)
            try {
                state.replace("C", {}, {}, { fail("uncertain replacement entered native close") },
                    { fail("uncertain replacement persisted") })
                fail("uncertain replacement succeeded")
            } catch (_: IllegalStateException) { }
            assertEquals(2, writes)
        }
    }

    @Test fun failedInitialMigrationCannotReinitializePastUncertainPreferenceState() = runBlocking {
        val state = ModelSelectionState<String>(TaskResourceArbiter(true))
        var memory: String? = null
        var writes = 0
        val persistence = ModelSelectionPersistence({ memory }, { memory = it; writes++; false })
        try { state.resolve { persistence.set("A"); "A" }; fail("migration must fail") }
        catch (failure: ModelSelectionPersistenceException) { assertFalse(failure.restored) }
        expectUncertain { state.current() }
        expectUncertain { persistence.current() }
        try { state.resolve { fail("uncertain migration retried"); "B" }; fail("migration was usable") }
        catch (_: IllegalStateException) { }
        assertEquals(2, writes)
    }

    @Test fun unexpectedPersistenceFailureCannotClaimUnchangedSnapshot() = runBlocking {
        val model = TaskResourceArbiter(true)
        val state = ModelSelectionState<String>(model)
        state.resolve { "A" }
        try { state.replace("B", {}, {}, {}, { error("unknown publication failure") }); fail("must fail") }
        catch (_: IllegalStateException) { }
        expectUncertain { state.current() }
    }

    @Test fun successfulPreferenceCommitPublishesOnlyAfterExactReadback() = runBlocking {
        val model = TaskResourceArbiter(true)
        val state = ModelSelectionState<String>(model)
        val old = state.resolve { "A" }
        var memory: String? = "A"
        val persistence = ModelSelectionPersistence({ memory }, {
            assertSame(old, state.current())
            assertNotNull(model.owner())
            memory = it
            true
        })
        state.replace("B", {}, {}, {}, { persistence.set(it) })
        assertEquals("B", state.current()!!.spec)
        assertEquals("B", persistence.current())
    }

    private fun expectUncertain(block: () -> Unit) {
        try { block(); fail("uncertain selection was usable") }
        catch (failure: IllegalStateException) { assertTrue(failure.message!!.contains("uncertain")) }
    }

}

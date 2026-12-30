package com.unoone.agent.voice

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Exercises the SAME owner used by VoiceModule with blocking constructor/smoke stand-ins.
 * Native speech and Android preference publication are separate device tests, not faked as PASS.
 */
class SpeechTransactionOwnerTest {
    private class Runtime {
        var selected = "old"
        var resident = "old"
        var closedOld = false
        var closedCandidate = false
        fun activate(check: () -> Unit, name: String, initialize: () -> Unit = {}) {
            var adopted = false
            try {
                initialize()
                check()
                selected = name
                resident = name
                adopted = true
                closedOld = true
            } finally { if (!adopted) closedCandidate = true }
        }
    }
    @Test fun blockedNativeCancelKeepsPreviousAndCleansCandidate() = runBlocking {
        val gate = SpeechTransactionOwner { 0L }; val runtime = Runtime()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val task = launch(Dispatchers.Default) {
            gate.run { check -> runtime.activate(check, "new") { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) } }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        task.cancel(); release.countDown(); task.join()
        assertEquals("old", runtime.selected); assertEquals("old", runtime.resident)
        assertFalse(runtime.closedOld); assertTrue(runtime.closedCandidate)
    }
    @Test fun stopWhileNativeBlockedRevokesWithoutNeedingJobCancellation() = runBlocking {
        val epoch = AtomicLong(); val gate = SpeechTransactionOwner { epoch.get() }; val runtime = Runtime()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val task = launch(Dispatchers.Default) {
            gate.run { check -> runtime.activate(check, "spoken") { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) } }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS)); epoch.incrementAndGet(); release.countDown(); task.join()
        assertEquals("old", runtime.selected); assertFalse(runtime.closedOld); assertTrue(runtime.closedCandidate)
    }
    @Test fun nativeInitFailureLeavesOldIntactThenNextSettingsOwnerCanCommit() = runBlocking {
        val gate = SpeechTransactionOwner { 0L }; val runtime = Runtime()
        assertTrue(runCatching { gate.run { check -> runtime.activate(check, "bad") { error("native init failed") } } }.isFailure)
        assertEquals("old", runtime.resident); assertFalse(runtime.closedOld)
        gate.run { runtime.activate(it, "settings") }
        assertEquals("settings", runtime.resident); assertEquals(runtime.resident, runtime.selected)
    }
    @Test fun concurrentSettingsAndSpokenDoNotOverlapOrRollbackNewCommit() = runBlocking {
        val gate = SpeechTransactionOwner { 0L }; val runtime = Runtime()
        val active = AtomicInteger(); val peak = AtomicInteger()
        val first = CountDownLatch(1); val release = CountDownLatch(1)
        val spoken = launch(Dispatchers.Default) {
            gate.run { check ->
                peak.updateAndGet { maxOf(it, active.incrementAndGet()) }
                try { runtime.activate(check, "spoken") { first.countDown(); check(release.await(5, TimeUnit.SECONDS)) } }
                finally { active.decrementAndGet() }
            }
        }
        assertTrue(first.await(5, TimeUnit.SECONDS))
        val settings = launch(Dispatchers.Default) { gate.run { check ->
            peak.updateAndGet { maxOf(it, active.incrementAndGet()) }
            try { runtime.activate(check, "settings") } finally { active.decrementAndGet() }
        } }
        spoken.cancel(); release.countDown(); joinAll(spoken, settings)
        assertEquals(1, peak.get()); assertEquals("settings", runtime.selected)
        assertEquals(runtime.selected, runtime.resident)
    }
    @Test fun cancelledPostCommitReturnDoesNotUndoTruthfulCommittedState() = runBlocking {
        val gate = SpeechTransactionOwner { 0L }; val runtime = Runtime()
        val committed = CountDownLatch(1); val release = CountDownLatch(1)
        val task = launch(Dispatchers.Default) { gate.run { check ->
            runtime.activate(check, "new")
            committed.countDown(); check(release.await(5, TimeUnit.SECONDS))
        } }
        assertTrue(committed.await(5, TimeUnit.SECONDS)); task.cancel(); release.countDown(); task.join()
        assertEquals("new", runtime.selected); assertEquals("new", runtime.resident)
        assertFalse(runtime.closedCandidate)
    }
}

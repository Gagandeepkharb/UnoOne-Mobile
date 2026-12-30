package com.unoone.agent.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PassiveCaptureHandoffTest {
    @Test fun midChunkAckPrecedesCaptureAndHide() = runBlocking {
        val handoff = PassiveCaptureHandoff()
        val owner = Any()
        val entered = CompletableDeferred<Unit>()
        val drained = CompletableDeferred<Unit>()
        var captureReady = 0
        var hidden = false
        assertTrue(handoff.claim(owner))
        val worker = async {
            if (handoff.acknowledge(owner) { entered.complete(Unit); drained.await(); true }) {
                captureReady++
                hidden = true
            }
        }
        entered.await()
        assertEquals(0, captureReady)
        assertFalse(hidden)
        drained.complete(Unit)
        worker.await()
        assertEquals(1, captureReady)
        assertTrue(hidden)
    }
    @Test fun oldReleaseCannotResumeNewPause() {
        val handoff = PassiveCaptureHandoff()
        val old = Any(); val fresh = Any()
        assertTrue(handoff.claim(old))
        assertTrue(handoff.release(old))
        assertTrue(handoff.claim(fresh))
        assertFalse(handoff.release(old))
        assertTrue(handoff.paused())
    }
    @Test fun deniedClaimAndFailedDrainNeverSignalReady() = runBlocking {
        val handoff = PassiveCaptureHandoff()
        val owner = Any()
        var ready = 0
        assertTrue(handoff.claim(owner))
        if (handoff.claim(Any())) ready++
        if (handoff.acknowledge(owner) { false }) ready++
        assertEquals(0, ready)
    }
    @Test fun wholeRepliesAreSerializedAndStoppedWaitersNeverPlay() = runBlocking {
        val generation = QueuedSpeechGeneration()
        val token = generation.capture()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val heard = mutableListOf<String>()
        val first = async {
            generation.play(token, listOf("start", "end")) {
                heard += it
                started.complete(Unit)
                release.await()
                com.unoone.agent.core.model.Result.Success(Unit)
            }
        }
        started.await()
        val reminder = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            generation.play(token, listOf("reminder")) {
                heard += it
                com.unoone.agent.core.model.Result.Success(Unit)
            }
        }
        assertEquals(listOf("start"), heard)
        generation.stop()
        release.complete(Unit)
        assertTrue(first.await() is com.unoone.agent.core.model.Result.Error)
        assertTrue(reminder.await() is com.unoone.agent.core.model.Result.Error)
        assertEquals(listOf("start"), heard)
        generation.play(generation.capture(), listOf("fresh", "trailing")) {
            heard += it
            com.unoone.agent.core.model.Result.Error("Audio unavailable")
        }
        assertEquals(listOf("start", "fresh"), heard)
    }

    @Test fun queuedSpeechAfterStopSuppressedButFreshAllowed() {
        val generation = QueuedSpeechGeneration()
        val queued = generation.capture()
        generation.stop()
        assertFalse(generation.current(queued))
        assertTrue(generation.current(generation.capture()))
    }

    // ── 2026-12-19 owner cure: a dead claimant can never hold the mic hostage ─────────────

    @Test fun deadClaimantIsReapedAndMicReturnsToWakeLane() {
        val handoff = PassiveCaptureHandoff()
        val doomed = Any()
        var alive = true
        assertTrue(handoff.claim(doomed) { alive })
        assertFalse(handoff.reapIfDead())
        assertTrue(handoff.paused())
        alive = false // the claimant died without running its finally
        assertTrue(handoff.reapIfDead())
        assertFalse(handoff.paused())
        assertTrue("a fresh capture must be admitted after the reap",
            handoff.claim(Any(), { true }))
    }

    @Test fun liveClaimantIsNeverReaped() {
        val handoff = PassiveCaptureHandoff()
        val owner = Any()
        assertTrue(handoff.claim(owner) { true })
        assertFalse(handoff.reapIfDead())
        assertTrue(handoff.paused())
        assertTrue(handoff.owns(owner))
    }

    @Test fun probelessClaimantIsNeverAssumedDead() {
        val handoff = PassiveCaptureHandoff()
        val owner = Any()
        assertTrue(handoff.claim(owner))
        assertFalse(handoff.reapIfDead())
        assertTrue(handoff.paused())
    }

    @Test fun staleReleaseCannotRevokeReapedStateOrSuccessor() {
        val handoff = PassiveCaptureHandoff()
        val dead = Any()
        var alive = true
        assertTrue(handoff.claim(dead) { alive })
        alive = false
        assertTrue(handoff.reapIfDead())
        assertFalse("the dead owner's release must not resurrect or double-free",
            handoff.release(dead))
        val fresh = Any()
        assertTrue(handoff.claim(fresh) { false })
        assertTrue(handoff.reapIfDead())
        assertFalse(handoff.paused())
    }
    @Test fun freshCaptureAfterDeadClaimantSucceeds() {
        val handoff = PassiveCaptureHandoff()
        val dead = Any()
        var alive = true
        assertTrue(handoff.claim(dead) { alive })
        alive = false
        assertTrue(handoff.reapIfDead())
        assertTrue("the successor claims cleanly",
            handoff.claim(Any()) { true })
        assertTrue(handoff.paused())
    }
}

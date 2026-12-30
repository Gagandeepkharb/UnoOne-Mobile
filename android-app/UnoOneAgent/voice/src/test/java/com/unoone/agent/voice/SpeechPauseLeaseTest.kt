package com.unoone.agent.voice
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
class SpeechPauseLeaseTest {
    @Test fun runningPassiveCaptureDrainsThenExcludesNewCaptureAndRestoresStop() = runBlocking {
        val handoff=PassiveCaptureHandoff(); val mic=MicrophoneLease(); val recorder=Any()
        assertTrue(mic.acquire(recorder))
        val events=mutableListOf<String>()
        val pause=SpeechPauseLease(handoff::claim, { token -> handoff.acknowledge(token) {
            events += "stop-and-join"; mic.release(recorder,true,true)
        } }, { events += "exclude"; mic.acquire(it) }, { mic.release(it,true,true) }, {
            events += "resume-stop-monitoring"; assertTrue(handoff.release(it)); assertTrue(mic.isIdle())
        })
        pause.acquire()
        assertTrue(pause.isHeld); assertFalse(mic.acquire(Any())); assertTrue(handoff.paused())
        pause.close();pause.close()
        assertFalse(handoff.paused()); assertTrue(mic.acquire(Any()))
        assertEquals(listOf("stop-and-join","exclude","resume-stop-monitoring"),events)
    }
    @Test fun failedDrainNeverAllocatesAndReleasesOnlyItsPause() = runBlocking {
        val handoff=PassiveCaptureHandoff(); val mic=MicrophoneLease();val recorder=Any();mic.acquire(recorder)
        var reserved=false
        val pause=SpeechPauseLease(handoff::claim,{false},{reserved=true;mic.acquire(it)},{mic.release(it,true,true)},{handoff.release(it)})
        try { pause.acquire(); fail("must refuse") } catch (_: IllegalStateException) {} finally {pause.close()}
        assertFalse(reserved);assertFalse(handoff.paused());assertFalse(mic.isIdle())
    }
    @Test fun cancellationDuringDrainRestoresPauseWithoutStealingRecorder() = runBlocking {
        val handoff=PassiveCaptureHandoff();val mic=MicrophoneLease();val recorder=Any();mic.acquire(recorder)
        val entered=CompletableDeferred<Unit>()
        val pause=SpeechPauseLease(handoff::claim,{entered.complete(Unit);awaitCancellation()},mic::acquire,{mic.release(it,true,true)},{handoff.release(it)})
        val job=launch {try {pause.acquire()}finally {pause.close()}}
        entered.await();job.cancelAndJoin()
        assertFalse(handoff.paused());assertFalse(mic.isIdle())
    }
}

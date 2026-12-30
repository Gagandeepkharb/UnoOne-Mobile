package com.unoone.agent.voice

import com.unoone.agent.core.model.Result
import com.unoone.agent.voice.tts.playPcmSequence
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SpeechOverlapTest {
    @Test fun prepareOnlyOneSentenceAheadDuringPlayback() = runBlocking {
        val events = mutableListOf<String>()
        val chunks = listOf("a","b","c")
        var active = ""
        val result = playPcmSequence(chunks, 5000, { true },
            prepare = { events += "prepare $it"; Result.Success(it) },
            start = { active = it; events += "play $it"; Result.Success(Unit) to 1L },
            finish = { events += "finish $active" })
        assertTrue(result.isSuccess)
        assertEquals(listOf("prepare a", "play a", "prepare b", "finish a",
            "play b", "prepare c", "finish b", "play c", "finish c"), events)
    }

    @Test fun stopDuringPreparationDiscardsTheNextBuffer() = runBlocking {
        val played = mutableListOf<String>()
        var allowed = true
        val result = playPcmSequence(listOf("one", "two", "three"), 5000, { allowed },
            prepare = { if (it == "two") allowed = false; Result.Success(it) },
            start = { played += it; Result.Success(Unit) to 1L }, finish = {})
        assertTrue(result.isError)
        assertEquals(listOf("one"), played)
    }

    @Test fun failedPlaybackCannotLaunchSpeculativeWork() = runBlocking {
        val generated = mutableListOf<String>()
        var finished = 0
        val result = playPcmSequence(listOf("one", "two"), 5000, { true },
            prepare = { generated += it; Result.Success(it) },
            start = { Result.Error("failed") to 0L }, finish = { finished++ })
        assertTrue(result.isError)
        assertEquals(listOf("one"), generated)
        assertEquals(1, finished)
    }

    @Test fun cancellationDrainsPreparationAndReleasesPlayer() = runBlocking {
        val second = CompletableDeferred<Unit>()
        var finished = false
        var cancelled = false
        val job = launch {
            playPcmSequence(listOf("one", "two"), 5000, { true },
                prepare = {
                    if (it == "two") {
                        second.complete(Unit)
                        try { awaitCancellation() } finally { cancelled = true }
                    }
                    Result.Success(it)
                },
                start = { Result.Success(Unit) to 3000L }, finish = { finished = true })
        }
        withTimeout(2000L) { second.await() }
        job.cancelAndJoin()
        assertTrue(finished && cancelled)
    }
}

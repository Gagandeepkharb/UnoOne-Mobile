package com.unoone.agent.ui.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ReplyReadControllerTest {
    @Test fun longReplyUsesOneVoiceSessionAcrossParagraphs() = runBlocking {
        val sentences = listOf("A".repeat(200) + ".", "B".repeat(220) + ".")
        val spoken = mutableListOf<String>()
        val reader = ReplyReadController({}, {})
        reader.start(this, sentences, { true }) { spoken += it; true }
        yield()
        assertEquals(listOf(sentences.joinToString(" ")), spoken)
    }

    @Test fun stopCancelsInFlightPlaybackBeforeItCanContinue() = runBlocking {
        val started = CompletableDeferred<Unit>(); val finish = CompletableDeferred<Unit>()
        val spoken = mutableListOf<String>(); var reading = false
        val reader = ReplyReadController({}, { reading = it })
        var cancelled = false
        reader.start(this, listOf("one", "two"), { true }) { text ->
            spoken += text
            started.complete(Unit)
            try { finish.await() } finally { cancelled = !finish.isCompleted }
            true
        }
        started.await(); reader.stop(); yield()
        assertTrue(cancelled)
        assertEquals(listOf("one two"), spoken); assertFalse(reading)
    }
    @Test fun stopAtCompletionCannotCaptureFreshGeneration() = runBlocking {
        val spoken = mutableListOf<String>(); var generation = 0L
        val reader = ReplyReadController({}, {})
        val ticket = generation
        reader.start(this, listOf("one", "two", "three"), { ticket == generation }) { spoken += it; generation++; true }
        yield(); yield()
        assertEquals(listOf("one two three"), spoken)
        reader.start(this, listOf("forbidden"), { ticket == generation }) { fail("Revoked"); false }
        yield()
    }
    @Test fun replacementCancelsOldSequenceAndRefusalDoesNotRetry() = runBlocking {
        val first = CompletableDeferred<Unit>(); val hold = CompletableDeferred<Unit>()
        val spoken = mutableListOf<String>()
        val reader = ReplyReadController({}, {})
        reader.start(this, listOf("old", "never"), { true }) { spoken += it; first.complete(Unit); hold.await(); true }
        first.await()
        reader.start(this, listOf("new", "also never"), { true }) { spoken += it; false }
        hold.complete(Unit); yield(); yield()
        assertEquals(listOf("old never", "new also never"), spoken)
    }
    @Test fun idleReaderDoesNotInterruptAnUnrelatedSpokenReminder() = runBlocking {
        var stops = 0
        val reader = ReplyReadController({ stops++ }, {})
        reader.stop()
        reader.start(this, listOf("old"), { false }) { error("Not allowed") }
        reader.stop()
        assertEquals(0, stops)
        reader.start(this, listOf("new"), { true }) { true }
        yield()
        reader.stop()
        assertEquals(0, stops)
    }

    @Test fun disabledAdmissionNeverStartsAudio() = runBlocking {
        var calls = 0
        ReplyReadController({}, {}).start(this, listOf("no"), { false }) { calls++; true }
        yield(); assertEquals(0, calls)
    }
}

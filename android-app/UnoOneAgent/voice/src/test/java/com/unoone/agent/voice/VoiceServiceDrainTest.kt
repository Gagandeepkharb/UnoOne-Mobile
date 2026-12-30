package com.unoone.agent.voice

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class VoiceServiceDrainTest {
    @Test fun stalledDecoderCannotDelayCaptureStopOrBeReleasedEarly() = runBlocking {
        val stopped = CompletableDeferred<Unit>()
        val decoded = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val drain = launch {
            drainVoiceService(
                stopCapture = { events += "capture stopped"; stopped.complete(Unit) },
                awaitDecoder = { decoded.await(); events += "decode acknowledged" },
                releaseDecoder = { events += "released" })
        }
        stopped.await(); yield()
        assertEquals(listOf("capture stopped"), events)
        assertTrue(drain.isActive)
        decoded.complete(Unit); drain.join()
        assertEquals(listOf("capture stopped", "decode acknowledged", "released"), events)
    }
}

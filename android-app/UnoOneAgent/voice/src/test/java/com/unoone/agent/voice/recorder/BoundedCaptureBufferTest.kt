package com.unoone.agent.voice.recorder

import org.junit.Assert.*
import org.junit.Test

class BoundedCaptureBufferTest {
    @Test fun stalledConsumerCannotAccumulateBeyondLimit() {
        val buffer = BoundedCaptureBuffer(16)
        assertTrue(buffer.append(ByteArray(16) { 7 }, 16))
        assertFalse(buffer.append(byteArrayOf(8), 1))
        assertArrayEquals(ByteArray(0), buffer.toByteArray())
    }
    @Test fun drainResetAndRevocationDiscardPreviousCapture() {
        val buffer = BoundedCaptureBuffer(8)
        assertTrue(buffer.append(byteArrayOf(1, 2), 2))
        assertArrayEquals(byteArrayOf(1, 2), buffer.toByteArray())
        buffer.reset()
        assertTrue(buffer.append(byteArrayOf(3), 1))
        assertArrayEquals(byteArrayOf(3), buffer.toByteArray())
    }
}

package com.unoone.agent.voice

import com.unoone.agent.voice.WakeCommandWindow.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeCommandWindowTest {
    private val window = WakeCommandWindow()

    @Test fun `wake only allows thinking time then expires without decoding silence`() {
        window.begin()
        repeat(39) { assertEquals(Decision.WAIT, window.observe(3200, false)) }
        assertEquals(Decision.NO_SPEECH, window.observe(3200, false))
        assertFalse(window.active)
        assertEquals("", window.finish("ambient speech"))
    }

    @Test fun `endpoint uses actual PCM duration and speech restarts trailing silence`() {
        window.begin()
        assertEquals(Decision.WAIT, window.observe(64000, false))
        assertEquals(Decision.WAIT, window.observe(3200, true))
        repeat(16) { assertEquals(Decision.WAIT, window.observe(1600, false)) }
        assertEquals(Decision.WAIT, window.observe(3200, true))
        assertEquals(Decision.WAIT, window.observe(27198, false))
        assertEquals(Decision.DECODE, window.observe(2, false))
    }

    @Test fun `keyword burst still needs verification and final decode consumes command grant`() {
        window.begin(withWake = true)
        assertTrue(window.includesWake)
        assertEquals(Decision.DECODE, window.observe(27200, false))
        assertEquals("unrelated speech", window.finish("unrelated speech"))
        assertFalse(window.active)
        assertFalse(window.includesWake)
    }

    @Test fun `reset clears retained audio and text before next command`() {
        window.begin(withWake = true)
        window.audio.add(byteArrayOf(2, 3))
        window.retain("prior command")
        window.reset()
        assertFalse(window.active)
        assertFalse(window.rolling)
        assertEquals(0, window.audio.size)
        window.begin()
        window.retain("open")
        assertEquals("open calendar", window.finish("calendar"))
        assertFalse(window.active)
        assertFalse(window.rolling)
    }
    @Test fun blankTailOnlyAfterSilence() {
        window.begin(); window.retain("open calendar"); window.startNextSegment()
        window.observe(3200,false); assertTrue(window.silentTail())
        assertEquals("open calendar",window.finish("")); assertFalse(window.silentTail())
        window.begin(); window.retain("call"); window.startNextSegment(); window.observe(3200,true)
        assertFalse(window.silentTail())
    }

    @Test fun `continuous speech consumes one grant across rolls including keyword prefix`() {
        val segment = 45 * 32_000
        assertEquals(segment, PcmChunkAccumulator.DEFAULT_MAX_BYTES)
        window.begin(withWake = true, prefixBytes = 16_000)
        assertEquals(Decision.WAIT, window.observe(segment - 16_000, true))
        window.retain("unoone send")
        window.startNextSegment()
        assertEquals(Decision.WAIT, window.observe(segment, true))
        window.retain("a message")
        window.startNextSegment()
        assertEquals(Decision.WAIT, window.observe(segment - 2, true))
        assertEquals(Decision.LIMIT, window.observe(2, true))
        assertFalse(window.active)
        assertFalse(window.rolling)
        assertFalse(window.includesWake)
        assertEquals("", window.finish("to Alice"))
        window.begin()
        assertEquals(Decision.WAIT, window.observe(3200, true))
        assertEquals(Decision.DECODE, window.observe(27200, false))
        assertEquals("calendar", window.finish("calendar"))
    }

    @Test fun `true endpoint exactly at limit still completes but overrun cannot dispatch`() {
        window.begin()
        window.observe(WakeCommandWindow.MAX_GRANT_BYTES - 27200, true)
        assertEquals(Decision.DECODE, window.observe(27200, false))
        assertEquals("open notes", window.finish("open notes"))
        window.begin()
        window.observe(WakeCommandWindow.MAX_GRANT_BYTES - 27198, true)
        assertEquals(Decision.LIMIT, window.observe(27200, false))
        assertEquals("", window.finish("open notes"))
    }

    @Test fun `poll targets remaining silence but never substitutes for actual samples`() {
        window.begin()
        window.observe(25600, false)
        assertEquals(100L, window.nextPollMs())
        window.observe(3200, true)
        window.observe(25600, false)
        assertEquals(50L, window.nextPollMs())
        assertEquals(Decision.WAIT, window.observe(1598, false))
        assertEquals(20L, window.nextPollMs())
        assertEquals(Decision.WAIT, window.observe(2, true))
        assertEquals(100L, window.nextPollMs())
        assertEquals(Decision.DECODE, window.observe(27200, false))
    }
}

package com.unoone.agent.background

import org.junit.Assert.assertEquals
import org.junit.Test

class WakePolicyTest {
    @Test fun `alarm and timer coalesce but a tail race leaves one successor`() {
        assertEquals(WakePolicy.Signal.KEEP, WakePolicy.signal(false, false))
        assertEquals(WakePolicy.Signal.COALESCED, WakePolicy.signal(false, true))
        assertEquals(WakePolicy.Signal.FOLLOW, WakePolicy.signal(true, false))
        assertEquals(WakePolicy.Signal.COALESCED, WakePolicy.signal(true, true))
    }

    @Test fun `revoked exact permission reports only the accepted fallback`() {
        val calls = mutableListOf<String>()
        val accepted = WakePolicy.register(true, {
            calls.add("exact")
            throw SecurityException()
        }, { calls.add("inexact") })
        assertEquals(WakePolicy.Alarm.INEXACT, accepted)
        assertEquals(listOf("exact", "inexact"), calls)
        assertEquals(WakePolicy.Alarm.INEXACT, WakePolicy.register(false, { error("denied") }, {}))
        assertEquals(WakePolicy.Alarm.EXACT, WakePolicy.register(true, {}, { error("duplicate") }))
    }

    @Test(expected = SecurityException::class)
    fun `failed fallback cannot produce confirmation`() {
        WakePolicy.register(true, { throw SecurityException() }, { throw SecurityException() })
    }

    @Test fun `an interrupted repeating slot neither spins nor delays a different imminent task`() {
        assertEquals(null, WakePolicy.nextTask(100, null, false, null, 50))
        assertEquals(150L, WakePolicy.nextTask(100, 20, false, null, 50))
        assertEquals(105L, WakePolicy.nextTask(100, 20, false, 105, 50))
        assertEquals(100L, WakePolicy.nextTask(100, 20, true, null, 50))
        assertEquals(120L, WakePolicy.nextTask(100, 120, false, null, 50))
    }
}

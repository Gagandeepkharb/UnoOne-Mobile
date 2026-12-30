package com.unoone.agent.assistant

import org.junit.Assert.*
import org.junit.Test

/** Pure JVM battery for the assistant sweep preferences (encode/decode/quiet hours). */
class AssistantPrefsTest {

    @Test fun `encode decode roundtrip preserves every field`() {
        val prefs = AssistantPrefs(
            enabled = true, quietStartMinute = 1320, quietEndMinute = 420,
            maxAlertsPerHour = 5, alertLeadMinutes = 90,
        )
        val decoded = AssistantPrefs.decode(prefs.encode())
        assertEquals(prefs, decoded)
    }

    @Test fun `null blank and corrupt json decode to defaults without throwing`() {
        assertEquals(AssistantPrefs(), AssistantPrefs.decode(null))
        assertEquals(AssistantPrefs(), AssistantPrefs.decode(""))
        assertEquals(AssistantPrefs(), AssistantPrefs.decode("not json at all"))
        assertEquals(AssistantPrefs(), AssistantPrefs.decode("{\"enabled\":"))
    }

    @Test fun `unknown fields are ignored and enabled defaults true`() {
        val prefs = AssistantPrefs.decode("{\"enabled\":true,\"futureField\":7,\"maxAlertsPerHour\":2}")
        assertTrue(prefs.enabled)
        assertEquals(2, prefs.maxAlertsPerHour)
        // enabled absent → default true (a corrupt store must never silently disable the agent)
        assertEquals(true, AssistantPrefs.decode("{\"maxAlertsPerHour\":2}").enabled)
        assertEquals(false, AssistantPrefs.decode("{\"enabled\":false}").enabled)
    }

    @Test fun `numeric fields clamp into honest ranges`() {
        assertEquals(20, AssistantPrefs.decode("{\"maxAlertsPerHour\":99}").maxAlertsPerHour)
        assertEquals(1, AssistantPrefs.decode("{\"maxAlertsPerHour\":0}").maxAlertsPerHour)
        assertEquals(720, AssistantPrefs.decode("{\"alertLeadMinutes\":99999}").alertLeadMinutes)
        assertEquals(5, AssistantPrefs.decode("{\"alertLeadMinutes\":1}").alertLeadMinutes)
    }

    @Test fun `normal quiet window is bounds-inclusive at start exclusive at end`() {
        val prefs = AssistantPrefs(quietStartMinute = 600, quietEndMinute = 660)
        assertFalse(prefs.isQuietHour(599))
        assertTrue(prefs.isQuietHour(600))
        assertTrue(prefs.isQuietHour(659))
        assertFalse(prefs.isQuietHour(660))
    }

    @Test fun `quiet window wrapping midnight covers both sides`() {
        // 22:00 → 07:00 spans midnight.
        val prefs = AssistantPrefs(quietStartMinute = 1320, quietEndMinute = 420)
        assertTrue(prefs.isQuietHour(0))
        assertTrue(prefs.isQuietHour(419))
        assertFalse(prefs.isQuietHour(420))
        assertFalse(prefs.isQuietHour(719))
        assertTrue(prefs.isQuietHour(1320))
        assertTrue(prefs.isQuietHour(1439))
    }

    @Test fun `unset or degenerate quiet window is never quiet`() {
        assertFalse(AssistantPrefs().isQuietHour(600))
        assertFalse(AssistantPrefs(quietStartMinute = 600, quietEndMinute = 600).isQuietHour(600))
        assertFalse(AssistantPrefs(quietStartMinute = -5, quietEndMinute = 660).isQuietHour(600))
    }
}
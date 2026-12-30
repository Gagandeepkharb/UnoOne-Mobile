package com.unoone.agent.task

import com.unoone.agent.core.task.TaskCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 2026-12-22 capability-cure pins (harness audit B1): a read-class app open is a launcher
 * startActivity — a visible foreground launch, never device automation. Every admitted command
 * scope must stop carrying UI_WRITE wholesale, so DistributionPolicy's UI_WRITE admission guard
 * keeps its meaning on restricted builds and restricted builds still admit normal command lanes.
 */
class NativeToolEffectsCapabilityTest {
    @Test fun `read-class open tools are UI_OPEN, never UI_WRITE`() {
        for (tool in listOf("open_app", "open_chrome", "open_calendar")) {
            assertEquals(TaskCapability.UI_OPEN, NativeToolEffects.capability(tool))
            assertNotEquals(TaskCapability.UI_WRITE, NativeToolEffects.capability(tool))
        }
    }
    @Test fun `knowledge and calendar reads are LOCAL_READ`() {
        for (tool in listOf("search_notes", "summarize_text", "check_calendar", "check_calendar_conflict", "resolve_contact")) {
            assertEquals(tool, TaskCapability.LOCAL_READ, NativeToolEffects.capability(tool))
        }
    }
    @Test fun `spoken replies and voice notes are AUDIO`() {
        for (tool in listOf("speak_response", "speak", "record_voice_note")) {
            assertEquals(TaskCapability.AUDIO, NativeToolEffects.capability(tool))
        }
    }
    @Test fun `web research stays BROWSER and device writes stay UI_WRITE`() {
        for (tool in listOf("web_search", "web_research")) {
            assertEquals(TaskCapability.BROWSER, NativeToolEffects.capability(tool))
        }
        for (tool in listOf("click_accessibility_node", "type_into_accessibility_node", "go_home", "go_back", "scroll", "system_control", "open_url")) {
            assertEquals(tool, TaskCapability.UI_WRITE, NativeToolEffects.capability(tool))
        }
    }
    @Test fun `screen reads stay UI_READ`() {
        for (tool in listOf("read_screen", "ocr_screen", "describe_scene")) {
            assertEquals(TaskCapability.UI_READ, NativeToolEffects.capability(tool))
        }
    }
}

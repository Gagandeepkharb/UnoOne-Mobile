package com.unoone.agent.safety

import com.unoone.agent.BrainUnavailableNotice
import com.unoone.agent.core.model.RiskLevel
import com.unoone.agent.safetyguard.SafetyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-11-16 user-journey findings: prompts, blocks and "no brain" must speak the owner's language. */
class OwnerFacingWordingTest {
    private val guard = SafetyGuard()
    private val knownTools = listOf("open_url", "open_calendar_insert", "open_dialer", "share_text", "read_screen", "ocr_screen",
        "open_camera", "create_skill", "long_press", "click", "type", "voice_recording", "draft_email", "delete_notes",
        "delete_all_notes", "export_data", "draft_email", "send_whatsapp", "system_control",
        "click_accessibility_node", "type_into_accessibility_node", "long_press_accessibility_node", "draft_whatsapp_message",
        "send_prepared_whatsapp", "create_calendar_event", "find_and_click", "fill", "describe_scene")

    @Test fun `no confirmation prompt shows an internal tool name`() {
        for (tool in knownTools) for (risk in listOf(RiskLevel.CONFIRM, RiskLevel.STRONG_CONFIRM)) {
            val message = ConfirmationWording.message(tool, risk)
            // internal names are snake_case identifiers; "type"/"click"/"fill" are also plain English verbs
            if (tool.contains("_")) assertFalse("$tool: $message", message.contains(tool))
            assertFalse("$tool: $message", message.contains("_"))
            assertFalse("$tool: $message", message.contains("Execute") || message.contains("This action ("))
            assertTrue(message.trim().endsWith("?") || message.contains("?"))
        }
    }

    @Test fun `every strong confirmation carries the prefix the dialog and the voice gate key on`() {
        for (tool in knownTools + "some_future_tool")
            assertTrue(tool, ConfirmationWording.message(tool, RiskLevel.STRONG_CONFIRM).startsWith("SECURITY CHECK"))
        // The two most destructive prompts used to OMIT the prefix and so got the weaker dialog.
        assertTrue(ConfirmationWording.message("delete_all_notes", RiskLevel.STRONG_CONFIRM).startsWith("SECURITY CHECK: Delete ALL notes?"))
        assertTrue(ConfirmationWording.message("export_data", RiskLevel.STRONG_CONFIRM).startsWith("SECURITY CHECK: Create a PLAINTEXT"))
        // …and a plain confirmation never carries it.
        for (tool in knownTools) assertFalse(ConfirmationWording.message(tool, RiskLevel.CONFIRM).startsWith("SECURITY CHECK"))
    }

    @Test fun `drafts say plainly that nothing is sent`() {
        for (tool in listOf("draft_email", "send_whatsapp", "draft_whatsapp_message"))
            assertTrue(ConfirmationWording.message(tool, RiskLevel.STRONG_CONFIRM).contains("Nothing is sent"))
    }

    @Test fun `an unknown tool still gets a prompt`() {
        assertEquals("Confirm: Execute brand_new_tool?", ConfirmationWording.message("brand_new_tool", RiskLevel.CONFIRM))
    }

    @Test fun `every hard block explains itself and offers the next step`() {
        val generic = "This request is blocked for safety. Nothing was done."
        val cases = mapOf(
            "pay the electricity bill" to "never pays", "open my bank app" to "never pays", "gpay 500 to rahul" to "never pays",
            "मुम्मी को 500 पैसे भेजो" to "never pays", "what is my otp" to "passwords", "read my saved passwords" to "passwords",
            "ओटीपी सुनाओ" to "passwords", "install whatsapp" to "does not install", "ye app install karo" to "does not install",
            "format the phone" to "does not format", "factory reset" to "does not format",
            "send a message to mom saying I am late" to "never sends", "send it now" to "never sends", "turant bhej do" to "never sends",
        )
        for ((input, expected) in cases) {
            assertEquals(input, RiskLevel.BLOCK, guard.classifyFromInput(input))
            val reason = guard.blockReason(input)
            assertTrue("$input → $reason", reason.contains(expected)); assertFalse(input, reason == generic)
        }
        assertTrue(guard.blockReason("send a message to mom").contains("draft a WhatsApp"))
        // an allowlisted word does not produce a money/reset explanation
        assertEquals(generic, guard.blockReason("give me information about Kaziranga"))
    }

    @Test fun `brain not loaded is explained, and a never-performed request says so instead`() {
        val msg = BrainUnavailableNotice.MODEL_UNAVAILABLE
        assertEquals(BrainUnavailableNotice.TITLE to BrainUnavailableNotice.DETAIL,
            BrainUnavailableNotice.forFailure(msg, "add a meeting with Priya", blocked = false) { error("unused") })
        assertEquals("Security Block" to "why",
            BrainUnavailableNotice.forFailure(msg, "pay the electricity bill", blocked = true) { "why" })
        assertNull("other failures keep the generic error", BrainUnavailableNotice.forFailure("disk full", "x", false) { "" })
        assertNull(BrainUnavailableNotice.forFailure(null, "x", false) { "" })
        assertFalse(BrainUnavailableNotice.DETAIL.contains("admission"))
        assertTrue(BrainUnavailableNotice.DETAIL.contains("Model status"))
    }
}

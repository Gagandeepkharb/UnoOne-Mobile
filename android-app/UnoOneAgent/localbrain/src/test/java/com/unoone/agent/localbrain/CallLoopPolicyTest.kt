package com.unoone.agent.localbrain

import com.unoone.agent.core.model.Result
import com.unoone.agent.core.model.ToolCall
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-19 owner call-loop policy: exactly which validator rejections earn ONE repair turn,
 *  what that repair prompt says (deterministic text naming the exact validator error), and the
 *  hard cap — a second failure is an honest error, never a guessed execution. */
class CallLoopPolicyTest {
    private fun err(msg: String) = Result.Error(msg)
    private fun ok(tool: String) = Result.Success(ToolCall(tool, JsonObject(emptyMap())))

    @Test fun `unknown tool and malformed args are repairable`() {
        assertTrue(GemmaPlanner.isRepairableToolCallError(err("Rejected unknown tool: whats_app")))
        assertTrue(GemmaPlanner.isRepairableToolCallError(err("Rejected malformed arguments for open_url: url required")))
    }

    @Test fun `everything else is not repairable`() {
        assertFalse(GemmaPlanner.isRepairableToolCallError(ok("open_chrome")))
        assertFalse(GemmaPlanner.isRepairableToolCallError(err("MODEL_BUSY")))
        val call = Result.Success(ToolCall("create_note", JsonObject(mapOf("title" to JsonPrimitive("x")))))
        assertFalse(GemmaPlanner.isRepairableToolCallError(call))
    }

    @Test fun `repair prompt names the exact error and the honest fallback`() {
        val prompt = GemmaPlanner.repairPrompt(err("Rejected unknown tool: whats_app"))
        assertTrue(prompt.contains("Rejected unknown tool: whats_app"))
        assertTrue(prompt.contains("speak_response"))
        assertTrue(prompt.contains("ONE tool call"))
    }
}

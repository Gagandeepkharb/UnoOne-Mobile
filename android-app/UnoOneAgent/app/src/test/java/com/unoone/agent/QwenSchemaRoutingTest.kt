package com.unoone.agent

import com.unoone.agent.core.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** LiteRT-LM provider shares the strict tool schema; GUI-Owl keeps its separate mobile_use protocol. */
class QwenSchemaRoutingTest {
    @Test fun `the LiteRT provider enforces strict schema rejection`() {
        assertEquals(setOf(BrainModelId.GEMMA_4_E2B), BrainModelRegistry.all.filter { it.runtime == BrainRuntime.LITERT_LM }.map { it.id }.toSet())
        BrainModelRegistry.all.filter { it.runtime == BrainRuntime.LITERT_LM }.forEach { profile ->
            assertEquals(profile, BrainSelectionPolicy.resolve(profile.manifestId, false))
            for ((tool, args) in listOf("invented" to "{}", "read_screen" to "{\"url\":\"https://attacker.invalid\"}", "system_control" to "{\"action\":\"click\"}")) {
                assertNotNull(profile.manifestId, ToolCallValidator.rejection(ToolCall(tool, Json.parseToJsonElement(args).jsonObject)))
            }
            assertNull(ToolCallValidator.rejection(ToolCall("read_screen", buildJsonObject {})))
        }
    }

    @Test fun `Owl is a separate provider with mobile use protocol`() {
        assertEquals(2, BrainModelRegistry.all.size)
        assertTrue(BrainModelRegistry.all.contains(BrainModelRegistry.GUI_OWL_1_5_4B_INSTRUCT))
        val marker = "<" + "tool_call>"
        val endMarker = "<" + "/" + "tool_call>"
        val raw = "Action: owl\n" + marker +
            "{\"name\":\"mobile_use\",\"arguments\":{\"action\":\"terminate\",\"status\":\"success\"}}" + endMarker
        assertEquals("terminate", com.unoone.agent.core.guiowl.OwlOutputCodec.decode(raw).action)
        assertNotNull(ToolCallValidator.rejection(ToolCall("mobile_use", buildJsonObject { put("action", "terminate") })))
    }

    @Test fun `removed ids cannot return and defaults hold`() {
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainSelectionPolicy.resolve(null, false))
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainSelectionPolicy.resolve("gemma-4-e4b", false))
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainSelectionPolicy.resolve("qwen3.5-2b-mnn", false))
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainSelectionPolicy.resolve("lfm2.5-1.2b-instruct-gguf", false))
        assertEquals(BrainRuntime.LITERT_LM, BrainModelRegistry.defaultProfile.runtime)
    }
}

package com.unoone.agent.task

import com.unoone.agent.core.model.ToolCall
import com.unoone.agent.core.task.TaskCapability
import com.unoone.agent.distribution.DistributionBuild
import com.unoone.agent.phonecontrol.ChromeLookup
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class DraftScopeTest {
    private val expected = if (DistributionBuild.DEVELOPMENT) TaskCapability.UI_WRITE else TaskCapability.UI_OPEN

    @Test fun manualDraftsStayBoundToExactArgumentsAndSelfSendRequiresAnAutomationBuild() {
        for (tool in listOf("open_calendar_insert", "create_calendar_event", "send_whatsapp",
            "draft_whatsapp_message", "send_prepared_whatsapp")) {
            val first = ToolCall(tool, buildJsonObject { put("title", "water basil") })
            val second = ToolCall(tool, buildJsonObject { put("title", "different") })
            assertEquals(tool, expected, NativeToolEffects.capability(first))
            assertFalse(TaskToolAuthorization.isReadClass(tool))
            assertNotEquals(TaskToolAuthorization.handle(first), TaskToolAuthorization.handle(second))
        }
    }

    @Test fun canonicalSearchDoesNotGrantGeneralLinkOrScreenAccess() {
        fun link(url: String) = ToolCall("open_url", buildJsonObject { put("url", url) })
        val safe = requireNotNull(ChromeLookup.url("monsoon news"))
        assertEquals(expected, NativeToolEffects.capability(link(safe)))
        assertNotEquals(TaskToolAuthorization.handle(link(safe)), TaskToolAuthorization.handle(link(safe + "x")))
        for (url in listOf("https://example.org", safe + "&next=other", safe + "#fragment", ChromeLookup.PREFIX))
            assertEquals(TaskCapability.UI_WRITE, NativeToolEffects.capability(link(url)))
        for (tool in listOf("click_accessibility_node", "type_into_accessibility_node", "go_home", "unknown"))
            assertEquals(TaskCapability.UI_WRITE, NativeToolEffects.capability(ToolCall(tool, buildJsonObject {})))
    }
}

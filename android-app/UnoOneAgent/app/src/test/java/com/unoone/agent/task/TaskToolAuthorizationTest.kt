package com.unoone.agent.task

import com.unoone.agent.core.model.ToolCall
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TaskToolAuthorizationTest {
    private fun call(tool: String = "create_note", body: String = "private value") =
        ToolCall(tool, buildJsonObject { put("body", body); put("title", "A") })

    @Test fun changedArgumentsDoNotInheritNativeGrant() {
        assertNotEquals(TaskToolAuthorization.handle(call()), TaskToolAuthorization.handle(call(body = "different")))
        assertNotEquals(TaskToolAuthorization.handle(call()), TaskToolAuthorization.handle(call(tool = "delete_notes")))
    }
    @Test fun keyOrderDoesNotInvalidateExactNativeGrant() {
        val reordered = ToolCall("create_note", buildJsonObject { put("title", "A"); put("body", "private value") })
        assertEquals(TaskToolAuthorization.handle(call()), TaskToolAuthorization.handle(reordered))
    }
    @Test fun scopeHandleContainsNoTypedData() {
        val handle = TaskToolAuthorization.handle(call())
        assertFalse(handle.contains("private value"))
        assertEquals(76, handle.length)
    }

    /**
     * 2026-12-20 read-class cure: a MODEL-PLANNED pure read (web research, notes lookup, a spoken
     * reply, opening a visible app) is granted by CLASS — its handle must not depend on arguments
     * invented at plan time. Writes keep the exact binding above.
     */
    @Test fun readClassGrantsByClassNotArguments() {
        for (tool in TaskToolAuthorization.READ_CLASS) {
            assertEquals(TaskToolAuthorization.handle(ToolCall(tool, buildJsonObject { put("a", "x") })),
                TaskToolAuthorization.handle(ToolCall(tool, buildJsonObject { put("a", "totally different") })))
            assertEquals("read-class:$tool", TaskToolAuthorization.handle(ToolCall(tool, buildJsonObject { })))
        }
    }
    @Test fun writesAndOpenUrlStayExactBound() {
        for (tool in listOf("create_note", "delete_all_notes", "send_whatsapp", "click_accessibility_node", "open_url", "type_into_accessibility_node")) {
            assertFalse("read-class leak: $tool", tool in TaskToolAuthorization.READ_CLASS)
            assertNotEquals(TaskToolAuthorization.handle(ToolCall(tool, buildJsonObject { put("q", "a") })),
                TaskToolAuthorization.handle(ToolCall(tool, buildJsonObject { put("q", "b") })))
        }
    }
}

package com.unoone.agent.localbrain

import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class NoteDeletionScopeTest {
    @Test fun querySubstringsNeverExpandToAllNotes() {
        listOf("small", "football", "callback", "All", "My Callback").forEach { query ->
            val call = requireNotNull(RuleBasedParser.parse("delete notes containing $query"))
            assertEquals("delete_notes", call.tool)
            assertEquals(query, call.args["query"]!!.jsonPrimitive.content)
        }
    }
    @Test fun allDeletionRequiresExplicitWholeEnvelope() {
        listOf("delete all notes", "remove all my notes", "clear notes all").forEach {
            assertEquals("delete_all_notes", RuleBasedParser.parse(it)?.tool)
        }
        listOf("delete notes", "delete note football", "don't delete all notes", "someone said delete all notes",
            "delete all notes containing small", "delete notes containing", "सभी नोट मत हटाओ").forEach {
            assertNull(it, RuleBasedParser.parse(it))
        }
    }
    @Test fun notePayloadCannotBecomeDeletionAuthority() {
        val call = requireNotNull(RuleBasedParser.parse("create note delete notes containing small"))
        assertEquals("create_note", call.tool)
    }
}

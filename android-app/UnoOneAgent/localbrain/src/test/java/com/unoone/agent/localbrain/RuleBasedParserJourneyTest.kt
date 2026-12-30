package com.unoone.agent.localbrain

import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 2026-11-16 user-journey findings. On the unmodified 0.11.0 parser every phrase in
 * [readPhrases] returned `create_note` — asking to SEE notes saved a new note containing the
 * question — and there was no deterministic search or list rule at all.
 */
class RuleBasedParserJourneyTest {
    @After fun restoreClock() { RuleBasedParser.now = { ZonedDateTime.now() } }

    private fun tool(s: String) = RuleBasedParser.parse(s)?.tool
    private fun arg(s: String, key: String) = RuleBasedParser.parse(s)?.args?.get(key)?.jsonPrimitive?.content

    @Test fun `searching notes is a search, never a new note`() {
        for ((phrase, query) in mapOf(
            "search my notes for plumber" to "plumber", "search notes for hotpot recipe" to "hotpot recipe",
            "find my notes about the Kaziranga trip" to "the Kaziranga trip", "look in my notes for wifi" to "wifi",
            "Search my notes for Plumber?" to "Plumber", "do I have a note about rent" to "rent",
            "what did I write about the invoice" to "the invoice", "show me my notes about Rahul" to "Rahul",
            "which notes mention the dentist" to "the dentist", "please search the notes for \"gate code\"" to "gate code",
        )) {
            assertEquals(phrase, "search_notes", tool(phrase))
            assertEquals(phrase, query, arg(phrase, "query"))
        }
    }

    @Test fun `listing notes is a search with an empty query`() {
        for (phrase in listOf("show my notes", "what notes do I have", "list all my notes", "my notes", "read my notes",
            "show me all of my notes.", "do I have any notes?", "mere notes dikhao", "मेरे नोट्स दिखाओ")) {
            assertEquals(phrase, "search_notes", tool(phrase))
            assertEquals(phrase, "", arg(phrase, "query"))
        }
    }

    @Test fun `questions and read requests that mention a note or remember do not save a note`() {
        for (phrase in listOf("do you remember what I said about Rahul", "is there a note somewhere", "can you find that note",
            "where is my note", "how many notes are there", "what is a sticky note", "did I note it down?"))
            assertNotEquals(phrase, "create_note", tool(phrase))
    }

    @Test fun `creating a note still works exactly as before`() {
        for ((phrase, content) in mapOf(
            "create note buy milk" to "buy milk", "add note: meeting at 5pm" to "meeting at 5pm",
            "note call the bank about the home loan" to "call the bank about the home loan",
            "remember to buy groceries" to "buy groceries", "take a note pick up the laundry" to "pick up the laundry",
            "create a note: information for the Kaziranga trip" to "information for the Kaziranga trip",
        )) {
            assertEquals(phrase, "create_note", tool(phrase))
            assertEquals(phrase, content, arg(phrase, "content"))
        }
    }

    @Test fun `a titled note gets its title and its content`() {
        val phrase = "create a note titled shopping list with content milk and bread"
        assertEquals("create_note", tool(phrase))
        assertEquals("shopping list", arg(phrase, "title"))
        assertEquals("milk and bread", arg(phrase, "content"))
        assertEquals("groceries", arg("add a note called groceries saying milk, bread and eggs", "title"))
        assertEquals("milk, bread and eggs", arg("add a note called groceries saying milk, bread and eggs", "content"))
    }

    @Test fun `filler words are not saved as part of the note`() {
        assertEquals("the plumber comes on Friday", arg("note that the plumber comes on Friday", "content"))
        assertEquals("kal doodh lana hai", arg("note banao kal doodh lana hai", "content"))
        assertEquals("create_note", tool("नोट बनाओ दूध लाना है"))
        assertEquals("दूध लाना है", arg("नोट बनाओ दूध लाना है", "content"))
    }

    @Test fun `deleting notes is unchanged`() {
        assertEquals("delete_notes", tool("delete notes about plumber"))
        assertEquals("delete_all_notes", tool("delete all my notes"))
    }

    @Test fun `time and date are answered from the device clock without a model`() {
        RuleBasedParser.now = { ZonedDateTime.of(2026, 11, 16, 14, 45, 0, 0, ZoneId.of("Asia/Kolkata")) }
        for (ask in listOf("what time is it", "What's the time?", "what is the time now", "current time", "time kya hai")) {
            assertEquals(ask, "speak_response", tool(ask)); assertEquals(ask, "It's 2:45 PM.", arg(ask, "text"))
        }
        for (ask in listOf("what's today's date", "what is the date today", "what day is it", "today's date?", "aaj kya tareekh hai")) {
            assertEquals(ask, "speak_response", tool(ask)); assertEquals(ask, "Today is Monday, 16 November 2026.", arg(ask, "text"))
        }
        // not a clock ask: left to the other lanes
        for (other in listOf("what time is the meeting", "set the time", "time to leave", "what is the date of Diwali"))
            assertNotEquals(other, "speak_response", tool(other))
        assertNull(RuleBasedParser.clockCall("remind me at what time is it"))
    }

    @Test fun `review 4 - after a colon the owner's words are kept exactly, even a question`() {
        assertEquals("create_note", tool("note: is the gate code 4821?")); assertEquals("is the gate code 4821?", arg("note: is the gate code 4821?", "content"))
        assertEquals("that guy from the bank called", arg("note: that guy from the bank called", "content"))
        assertEquals("call mom?", arg("take a note: call mom?", "content"))
        // without a colon a question that mentions a note is still not a new note
        assertEquals("search_notes", tool("is there a note about rent?")); assertNull(RuleBasedParser.parse("do you remember what I said?"))
    }
}

package com.unoone.agent.localbrain

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 2026-11-15 owner: deterministic deep-research rule — the native parser is the only scope
 * authority, so "research X" must parse to web_research directly (DIRECT read, no approval card).
 */
class RuleBasedParserResearchTest {

    @Test
    fun researchPrefixParsesToWebResearchWithQuery() {
        val call = RuleBasedParser.parse("research latest gemini model releases")
        assertEquals("web_research", call?.tool)
        assertEquals("latest gemini model releases", ((call?.args as? JsonObject)?.get("query") as? JsonPrimitive)?.content)
    }

    @Test
    fun inDepthPhrasingParsesAndStripsResearchWord() {
        val call = RuleBasedParser.parse("In-depth research on climate change effects")
        assertEquals("web_research", call?.tool)
        val q = ((call?.args as? JsonObject)?.get("query") as? JsonPrimitive)?.content
        assertEquals("on climate change effects", q)
    }

    @Test
    fun noteSearchPhrasingStaysUnrouted() {
        // Guard contract: note phrasing must NOT become a web fetch. (The earlier note rule owns
        // it deterministically — pre-existing — and the web_research hijack stays impossible.)
        assertFalse(
            "note research phrasing must not route to web_research",
            RuleBasedParser.parse("research my notes about the trip")?.tool == "web_research"
        )
    }

    // --- 2026-11-15 owner live failure: "what is the current news" got a conversational
    // refusal because the brain may answer without proposing a tool. News/fact asks are
    // deterministic DIRECT web_search reads now. -------------------------------------------

    @Test
    fun currentNewsParsesToWebSearchWithStrippedQuery() {
        val call = RuleBasedParser.parse("what is the current news")
        assertEquals("web_search", call?.tool)
        assertEquals("current news", ((call?.args as? JsonObject)?.get("query") as? JsonPrimitive)?.content)
    }

    @Test
    fun weatherAskParsesToWebSearch() {
        val call = RuleBasedParser.parse("what is the weather in delhi")
        assertEquals("web_search", call?.tool)
        assertEquals("weather in delhi", ((call?.args as? JsonObject)?.get("query") as? JsonPrimitive)?.content)
    }

    @Test
    fun notePhrasingMentioningNewsNeverHijacksWeb() {
        assertFalse(
            "note phrasing must never become a web read",
            RuleBasedParser.parse("create note news channel meeting")?.tool == "web_search"
        )
    }
}

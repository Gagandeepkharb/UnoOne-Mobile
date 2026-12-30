package com.unoone.agent.localbrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2026-12-20 owner universal-web cure: the chat lane's USE_WEB_LOOKUP sentinel — the model
 *  decides when a question needs live facts (any topic, any phrasing) and the harness fetches. */
class WebLookupSentinelTest {
    @Test fun `parses the query from the sentinel line`() {
        assertEquals(
            "india sri lanka match score",
            WebLookupSentinel.parse("USE_WEB_LOOKUP: india sri lanka match score"))
        assertEquals(
            "next flight to assam tomorrow",
            WebLookupSentinel.parse("USE_WEB_LOOKUP: next flight to assam tomorrow"))
    }

    @Test fun `plain answers have no sentinel`() {
        assertNull(WebLookupSentinel.parse("IELTS is an English language test."))
        assertNull(WebLookupSentinel.parse(""))
        assertNull(WebLookupSentinel.parse("use web lookup for me please"))
    }

    @Test fun `sentinel with extra prose still extracts when the line starts clean`() {
        assertEquals(
            "india sri lanka match",
            WebLookupSentinel.parse(
                "Some preamble.\nUSE_WEB_LOOKUP: india sri lanka match"))
    }
}

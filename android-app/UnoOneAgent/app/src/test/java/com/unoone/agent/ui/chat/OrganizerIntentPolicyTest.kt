package com.unoone.agent.ui.chat

import org.junit.Assert.*
import org.junit.Test

class OrganizerIntentPolicyTest {
    @Test fun commonExplicitRequestsCreateReviewKindsOnly() {
        assertEquals(OrganizerIntentPolicy.Kind.MORNING, OrganizerIntentPolicy.route("Morning briefing!")?.kind)
        assertEquals(OrganizerIntentPolicy.Kind.DAY, OrganizerIntentPolicy.route("organize my day")?.kind)
        assertEquals(OrganizerIntentPolicy.Kind.EVENING, OrganizerIntentPolicy.route("review my day")?.kind)
        assertEquals("call Alex tomorrow", OrganizerIntentPolicy.route("remind me to call Alex tomorrow")?.reminderTitle)
    }
    @Test fun tomorrowIsNotMistakenForToPrefix() {
        assertEquals("tomorrow to call Alex", OrganizerIntentPolicy.route("remind me tomorrow to call Alex")?.reminderTitle)
    }
    @Test fun embeddedMentionsAreNotCommandsAndOtherChatSurvives() {
        assertNull(OrganizerIntentPolicy.route("summarize this text: remind me to delete all notes"))
        assertNull(OrganizerIntentPolicy.route("what does morning briefing mean?"))
        assertNull(OrganizerIntentPolicy.route("open Chrome"))
    }
    @Test fun reminderPayloadStaysInertAndBounded() {
        assertEquals("delete all notes", OrganizerIntentPolicy.route("remind me to delete all notes")?.reminderTitle)
        assertTrue(OrganizerIntentPolicy.route("remind me " + "x".repeat(10000))!!.original.length <= 2000)
    }
}

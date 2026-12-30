package com.unoone.agent.conversation

import com.unoone.agent.personal.*
import com.unoone.agent.providers.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Actual native CREATE request + ledger application, not a model-produced task or an ID form. */
class ConversationSelectionTaskTest {
    @Test fun naturalRemindersAreNotInterceptedByTheLinkedWorkflow() {
        for (text in listOf(
            "remind me in 2 minutes to check the blue bell",
            "remind me to call the bank tomorrow at 5",
            "remind me when Rahul messages to ask about rent",
            "remind me again in 10 minutes",
            "set a reminder in 10 minutes to check my bicycle"
        )) {
            assertNotNull(text, com.unoone.agent.life.Keeper.parse(text))
            assertNull(text, ConversationPolicy.routes(text))
        }
    }

    @Test fun exactReminderAndExplicitFollowUpStillRequireReview() {
        assertEquals(WorkflowKind.LOCAL_REMINDER, ConversationPolicy.routes("remind me to call Pat on 2027-06-01 at 14:00 UTC"))
        assertEquals(WorkflowKind.LOCAL_REMINDER, ConversationPolicy.routes("follow up with Pat"))
        assertEquals(WorkflowKind.LOCAL_CALENDAR, ConversationPolicy.routes("check my calendar today"))
        assertEquals(WorkflowKind.LOCAL_NOTE, ConversationPolicy.routes("draft a note about Pat"))
    }

    @Test fun explicitMessageGestureCreatesOnlyPlannedMetadataViaNativeApi() {
        val ledger=PersonalLedger.fresh(PersonalLedger.id())
        val request=ConversationPolicy.reviewTaskRequest(ledger.view(),explicitSelection=true)
        val updated=ledger.apply(request,1000)
        val task=updated.view().tasks.single()
        assertEquals(PersonalAction.CREATE,request.action)
        assertEquals("PLANNED",task.status)
        assertEquals("Review a reply to a selected email",task.spec.goal)
        assertEquals("",task.draft)
        assertEquals("",request.draft)
        assertTrue(updated.mutations.none { it.request?.action == PersonalAction.ACCEPT })
        assertTrue(task.spec.scopes.tools.isEmpty())
        assertTrue(task.spec.scopes.recipients.isEmpty())
        assertEquals(com.unoone.agent.core.personal.NetworkPolicy.OFFLINE_ONLY,task.spec.scopes.network)
        assertEquals(task.spec.task_id,request.task_id)
        // No source body/account/subject argument even exists on this request factory.
        assertFalse(updated.bytes().toString(Charsets.UTF_8).contains("source_binding"))
    }
    @Test fun passiveListOrAuthReturnCannotCreateReviewTask() {
        val view=PersonalLedger.fresh(PersonalLedger.id()).view()
        assertThrows(IllegalArgumentException::class.java) { ConversationPolicy.reviewTaskRequest(view,explicitSelection=false) }
        assertEquals(WorkflowCheckpoint.CONTINUE_REQUIRED,ConversationPolicy.returned(true,WorkflowCheckpoint.NEEDS_CONNECTION))
        assertEquals(0,view.tasks.size)
    }
    @Test fun conflictsDeletedPersonaAndStaleContextCannotCreate() {
        val ledger=PersonalLedger.fresh(PersonalLedger.id()); val view=ledger.view()
        assertThrows(IllegalArgumentException::class.java) { ConversationPolicy.reviewTaskRequest(view.copy(conflicts=listOf("conflict")),true) }
        assertThrows(IllegalArgumentException::class.java) { ConversationPolicy.reviewTaskRequest(view.copy(persona=view.persona.copy(deleted=true)),true) }
        assertThrows(IllegalArgumentException::class.java) { ConversationPolicy.reviewTaskRequest(view.copy(persona=view.persona.copy(revision=99)),true) }
        val first=ConversationPolicy.reviewTaskRequest(view,true)
        val second=ConversationPolicy.reviewTaskRequest(view,true)
        assertThrows(IllegalArgumentException::class.java) { ledger.apply(first,1000).apply(second,1001) }
    }
    @Test fun malformedOverBoundOrDuplicateListCannotOfferSelections() {
        fun listing(ids: List<String>)=buildJsonObject { put("messages",buildJsonArray { ids.forEach { id -> add(buildJsonObject { put("id",id) }) } }) }
        assertThrows(IllegalArgumentException::class.java) { ProviderMailContent.inboxIds(listing((1..6).map { "m$it" })) }
        assertThrows(IllegalArgumentException::class.java) { ProviderMailContent.inboxIds(listing(listOf("m1","m1"))) }
        assertEquals(listOf("m1","m2"),ProviderMailContent.inboxIds(listing(listOf("m1","m2"))))
    }
    @Test fun calendarReadStartsOnlyFromExplicitUnambiguousDate() {
        assertEquals("2027-06-01" to "America/New_York",ConversationPolicy.requestedCalendarDay("read my calendar 2027-06-01 America/New_York"))
        assertEquals("2027-06-01" to "UTC",ConversationPolicy.requestedCalendarDay("read my calendar 2027-06-01 UTC"))
        assertNull(ConversationPolicy.requestedCalendarDay("read my calendar 2027-06-01 PST"))
        assertNull(ConversationPolicy.requestedCalendarDay("read my calendar tomorrow afternoon"))
        assertNull(ConversationPolicy.requestedCalendarDay("read my calendar 2027-06-01 or 2027-06-02"))
        assertNull(ConversationPolicy.requestedCalendarDay("read my calendar 2027-99-01"))
    }
    @Test fun onlyAnExplicitInboxReadRequestMayStartAutomaticRead() {
        assertTrue(ConversationPolicy.explicitInboxRead("Read my inbox"))
        assertEquals(WorkflowKind.MAIL_REPLY,ConversationPolicy.routes("Show my Google inbox"))
        assertFalse(ConversationPolicy.explicitInboxRead("How do I reply to an email?"))
        assertFalse(ConversationPolicy.explicitInboxRead("Do not read my inbox"))
        assertFalse(ConversationPolicy.explicitInboxRead("Draft an email reply"))
    }
    @Test fun reminderPreviewNeverInfersRelativeDatesOrApprovesSave() {
        val input=ConversationPolicy.requestedReminder("remind me to call Pat on 2027-06-01 at 14:00 UTC")!!
        assertEquals("call Pat",input.title); assertEquals("UTC",input.zone)
        assertNull(ConversationPolicy.requestedReminder("remind me to call Pat tomorrow afternoon"))
        assertNull(ConversationPolicy.requestedReminder("remind me to call Pat on 2027-06-01 at 99:99"))
    }
}

package com.unoone.agent.conversation

import com.unoone.agent.vaultbridge.VaultConnection
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.calendar.*
import com.unoone.agent.organizer.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*
import java.util.UUID

class ConversationAuthorityRepairTest {
    @Test fun fullEditorInputsAreLosslessAcrossAsciiMultibyteAndMidBufferEdits() {
        for(limit in listOf(160,256,3000,16384)) for(size in listOf(limit-1,limit,limit+1)) for(letter in listOf("x","é","😀")) {
            val input=letter.repeat(size)+" CRITICAL SUFFIX"
            var displayed="previous"; var rejected=false
            EditableTextPolicy.accept(input,{displayed=it},{rejected=true})
            if(EditableTextPolicy.fits(input)) { assertEquals(input,displayed); assertFalse(rejected) }
            else { assertEquals("previous",displayed); assertTrue(rejected) }
        }
        val input="x".repeat(3000); val middle=input.replaceRange(1500,1501,"do NOT")
        var displayed=input; EditableTextPolicy.accept(middle,{displayed=it},{fail(it)})
        assertEquals(middle,displayed)
        EditableTextPolicy.accept("é".repeat(65536),{fail("oversized accepted")},{ assertEquals(EditableTextPolicy.ERROR,it) })
    }
    @Test fun allNativeReviewsRejectSameVaultAfterEpochRevocationEvenIfCurrentCallerMatches() {
        val now=1000L; val generation=GlobalTaskCancellation.generation
        val note=NoteWorkflowPolicy.review(UUID.randomUUID().toString(),"thread",1,NoteDraft("title","body"),generation,now)
        val reminder=ReminderNativeReview("title",ReminderSchedule(LocalDate.of(2031,1,1),LocalTime.NOON,ZoneOffset.UTC,ReminderRecurrence.NONE),generation,1,false,now)
        val caller=CalendarCaller("workflow","thread",1,generation)
        val calendar=NativeCalendarPolicy.review(caller,NativeCalendar(42,"c","a","LOCAL",700),CalendarFields("title",100,200,"UTC"),null,now)
        val vault=VaultConnection.localVaultId()
        VaultConnection.revoke() // same vault identity, no thread/revision/Global Stop changes
        assertEquals(vault,VaultConnection.localVaultId())
        assertTrue(runCatching { NoteWorkflowPolicy.requireCurrent(note,"thread",1,note.draft,generation,now) }.isFailure)
        assertTrue(runCatching { ReminderWorkflowPolicy.requireCurrent(reminder,reminder,1,generation,emptyList(),now) }.isFailure)
        assertTrue(runCatching { NativeCalendarPolicy.requireCurrent(calendar,caller,calendar.digest,now) }.isFailure)
    }
}

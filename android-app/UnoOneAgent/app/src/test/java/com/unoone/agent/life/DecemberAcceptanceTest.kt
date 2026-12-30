package com.unoone.agent.life
import com.unoone.agent.mail.MailAsk
import com.unoone.agent.mail.MailItem
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
class DecemberAcceptanceTest {
    private val today = LocalDate.of(2026,12,31)
    @Test fun voiceCalendarDatesDoNotDrift() {
        for (ask in listOf("Show today's calendar", "आज की मीटिंग बताओ", "আজি মোৰ মিটিং দেখুওৱা"))
            assertEquals(ask, CalendarAsk.Ask(today,1), CalendarAsk.parse(ask,today))
        for (ask in listOf("Read tomorrow's meetings", "कल का कैलेंडर दिखाओ", "কাইলৈ সভা কি আছে"))
            assertEquals(ask, CalendarAsk.Ask(today.plusDays(1),1), CalendarAsk.parse(ask,today))
        assertNull(CalendarAsk.parse("delete tomorrow's meetings",today))
        assertEquals(PhoneAsk.Ask.Call("प्रिया"), PhoneAsk.parse("call प्रिया"))
    }
    @Test fun onlyExplicitRecallCanUseConcepts() {
        val facts = listOf(LivingMemory.Fact(1,"Priya's medication is X",1,LivingMemory.Status.REPLACED),LivingMemory.Fact(2,"Priya's medication is Y",2),LivingMemory.Fact(3,"Rahul's medication is Z",3))
        for (query in listOf("Priya medicine", "Priya दवा", "Priya ঔষধ")) {
            assertEquals(listOf(facts[1]),LivingMemory.recall(query,facts,true))
            assertTrue(LivingMemory.recall(query,facts,false).isEmpty())
            assertTrue(LivingMemory.forgetTargets(query,facts).isEmpty())
        }
        assertTrue(LivingMemory.recall("Raj medicine",facts,true).isEmpty())
    }
    @Test fun boundedMailDoesNotClaimACompleteSenderSearch() {
        val q = requireNotNull(MailAsk.parse("any mail from Priya"))
        val none = MailAsk.say(q,emptyList(),"work@example.org",true,today,ZoneId.of("UTC"))
        assertTrue(none.contains("Older matches are unknown"))
    }
    @Test fun inboxBriefDisclosesItsSource() {
        val query = requireNotNull(MailAsk.parse("Give me a summary of my important emails"))
        val result = MailAsk.say(query,listOf(MailItem(1,"Priya","p@example.org","Invoice",0,true)),"work@example.org",false,today,ZoneId.of("UTC"))
        assertTrue(result.contains("subjects only")); assertTrue(result.contains("Invoice"))
        assertNull(MailAsk.parse("forward my important emails"))
    }
}

// UnoOne Mobile public edition. Modified for source publication. See root NOTICE.md.
package com.unoone.agent.life
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import com.unoone.agent.research.PublicResearch
class PocketRecallTest {
    @Test fun publicRecallRespectsQualifiersAndDeletionsWithoutOptionalVectors() {
        org.junit.Assume.assumeTrue(PocketVectors::class.java.getResource("/unoone/potion2.q8") == null)
        val bike = LivingMemory.Fact(3, "My bicycle needs repairs", 4)
        val items = listOf(saved, bike, bike)
        assertEquals(listOf(bike.text), OnDeviceRecall.related("bike maintenance",items).map { it.text })
        for (q in listOf("bike", "bike maintenance in Paris", "forget bike maintenance", "car balance", "train reservation")) {
            assertTrue(q, OnDeviceRecall.related(q,items).isEmpty())
        }
        assertTrue(OnDeviceRecall.related("bike maintenance",listOf(bike.copy(status=LivingMemory.Status.REPLACED))).isEmpty())
        assertTrue(OnDeviceRecall.related("bike maintenance",listOf(bike.copy(text="My bike repairs password"))).isEmpty())
        assertTrue(OnDeviceRecall.related("bike maintenance",emptyList()).isEmpty())
    }
    private val saved=LivingMemory.Fact(1,"My car needs repairs at the garage",1)
    @Test fun retrievesWhenNoTermsOverlapAndHonorsDeletion() {
        org.junit.Assume.assumeNotNull(PocketVectors::class.java.getResource("/unoone/potion2.q8"))
        val rows=listOf(saved,LivingMemory.Fact(2,"I enjoy piano music and violin concerts",3))
        assertTrue(LivingMemory.recall("automobile maintenance",rows,true).isEmpty())
        assertEquals(saved.text,OnDeviceRecall.related("automobile maintenance",rows).first().text)
        assertTrue(OnDeviceRecall.related("automobile maintenance", rows.drop(1)).isEmpty())
        assertTrue(OnDeviceRecall.related("automobile maintenance",listOf(saved.copy(status=LivingMemory.Status.REPLACED))).isEmpty())
        assertTrue(OnDeviceRecall.related("forget automobile maintenance",rows).isEmpty())
        assertTrue(OnDeviceRecall.related("automobile maintenance",listOf(saved.copy(text="my car password is personal"))).isEmpty())
    }
    @Test fun freshEncoderAndCacheResetPreserveIdentity() {
        org.junit.Assume.assumeNotNull(PocketVectors::class.java.getResource("/unoone/potion2.q8"))
        val encoder=PocketVectors.load();val a=encoder.embed("automobile maintenance")!!
        OnDeviceRecall.clear(); val b=PocketVectors.load().embed("automobile maintenance")!!
        assertArrayEquals(a,b,0f);assertEquals(1f,PocketVectors.dot(a,b),0.0001f)
        assertNull(encoder.embed("1234"));assertTrue(OnDeviceRecall.related("space telescope",listOf(saved)).isEmpty())
    }
    @Test fun researchScheduleStaysOnReadOnlyLane() {
        val now=LocalDateTime.of(2026,12,13,11,0)
        for (topic in listOf("research ISRO","latest updates on ISRO","news about cricket")) {
            val order=StandingOrder.parse("every morning at 8 am $topic",now) as StandingOrder.Ask.Make
            assertEquals(topic,order.instruction);assertTrue(order.byRule)
        }
        for(topic in listOf("research my messages","research private notes","research ISRO then send money","research me@abc.org")) assertFalse(PublicResearch.schedulable(topic))
    }
}

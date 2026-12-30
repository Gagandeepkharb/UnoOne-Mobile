package com.unoone.agent.research

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.time.Instant

class PublicResearchTest {
    private val now = Instant.parse("2026-01-10T10:00:00Z")
    private fun rss(vararg items: String) = "<rss><channel>${items.joinToString("")}</channel></rss>"
    private fun item(title: String = "India solar output rises", id: String = "1", day: Int = 10,
                     source: String = "Newsdesk", origin: String = "example.com", hour: String = "09") =
        """<item><title>$title - $source</title><link>https://news.google.com/rss/articles/$id</link>
           <pubDate>$day Jan 2026 $hour:00:00 GMT</pubDate><source url="https://$origin">$source</source></item>"""
    private val wiki = """{"query":{"pages":[
        {"title":"Solar power","extract":"Solar power is energy obtained from sunlight.","pageid":23,"index":2},
        {"title":"Solar","extract":"Solar can mean several different things in different places.","pageid":11,"index":1,"pageprops":{"disambiguation":""}}
        ]}}"""

    @Test fun possibleCorrectionsAreFlaggedWithoutPickingAWinner() {
        val a=Evidence.Headline("Dhubri officer injured during firing","A","",now,false)
        assertNotNull(Evidence.caution(listOf(a,a.copy(title="Dhubri firing: police clarifies incident"))))
        assertNull(Evidence.caution(listOf(a,a.copy(title="Solar prices not rising"))))
        assertNull(Evidence.caution(listOf(a,a.copy(title="Dhubri firing under investigation"))))
    }
    @Test fun routesOnlyExplicitCommands() {
        listOf("research solar", "Please latest updates on Pune?", "NEWS ABOUT taxes").forEach { assertTrue(PublicResearch.accepts(it)) }
        listOf("send news about Pune", "researcher", "open browser", "what is solar?").forEach { assertFalse(PublicResearch.accepts(it)) }
    }

    @Test fun publicAndOfflineGuards() = runBlocking {
        var calls = 0
        for (query in listOf("research", "research my inbox", "research someone@example.org", "news about OTP", "research ${"t".repeat(181)}", "research public")) {
            val answer = PublicResearch.lookup(query, { query.endsWith("public") }, { now }, { _, _ -> calls++; rss() })!!
            assertFalse(answer.ok)
            assertFalse(answer.text.contains("Online lookup"))
        }
        assertEquals(0, calls)
    }

    @Test fun publicResearchCombinesEvidenceWithoutReadingUrlsAloud() = runBlocking {
        val urls = mutableListOf<String>()
        val result = PublicResearch.lookup("research Solar & power", { false }, { now }, { url, guard ->
            guard(); urls += url
            if (url.startsWith("https://news.google.com/")) rss(item("Solar power expands")) else wiki
        })!!
        assertTrue(result.ok)
        assertTrue(urls.size == 2 && urls.all { "Solar+%26+power" in it })
        assertTrue("hl=en-IN" in urls.first() && urls.last().startsWith("https://en.wikipedia.org/"))
        assertTrue("curid=23" in result.text && "rss/articles/1" in result.text)
        assertTrue("sunlight" in result.spoken && "Newsdesk" in result.spoken && "14:30 IST" in result.spoken)
        assertFalse("https" in result.spoken || "curid=11" in result.text)
        assertTrue("not independently verified" in result.text)
    }

    @Test fun filtersOldFutureIrrelevantUnsafeAndRepeatedHeadlines() {
        val results = Evidence.headlines(rss(
            item(), item("India SOLAR output rises!", "2", source = "PIB", origin = "pib.gov.in", hour = "08"),
            item("India solar panels added", "3", day = 1), item("India solar plans", "4", hour = "11"),
            item("India elections begin", "5"), item("India solar plant opens", "6").replace("news.google.com", "news.google.com.example"),
            item("Solar forecast India", "7").replace("GMT", "invalid"), item("India solar spending", "2", day = 9)
        ), setOf("india", "solar"), now)
        assertEquals(listOf("PIB"), results.map { it.publisher })
    }

    @Test fun newsNeverSubstitutesOldBackground() = runBlocking {
        val response = PublicResearch.lookup("latest updates on solar", { false }, { now }, { url, _ ->
            assertTrue(url.startsWith("https://news.google.com/")); rss(item(day = 1))
        })!!
        assertFalse(response.ok)
        assertTrue("no matching dated headlines" in response.text)
    }

    @Test fun errorsAreNotEmptyResultsAndPartialAnswersAreLabeled() = runBlocking {
        val unsafe = """<!DOCTYPE rss [<!ENTITY x SYSTEM "file:///not-read">]><rss><channel/></rss>"""
        for (body in listOf(unsafe, "<html/>", "<rss>")) {
            val failure = PublicResearch.lookup("news about solar", { false }, { now }, { _, _ -> body })!!
            assertFalse(failure.ok)
            assertTrue("couldn't retrieve" in failure.spoken)
        }
        val partial = PublicResearch.lookup("research solar", { false }, { now }, { url, _ ->
            if ("wikipedia" in url) wiki else throw SocketTimeoutException()
        })!!
        assertTrue(partial.ok && "timed out" in partial.spoken && "sunlight" in partial.spoken)
    }

    @Test fun offlineChangeStopsBeforeSecondProvider() = runBlocking {
        var calls = 0
        val result = PublicResearch.lookup("research solar", { calls != 0 }, { now }, { _, _ -> calls++; rss(item()) })!!
        assertEquals(1, calls)
        assertFalse(result.ok)
        assertTrue("may already have been sent" in result.text && "Wikipedia" !in result.text)
    }

    @Test fun stopAndCoroutineCancellationPropagate() = runBlocking {
        for (stop in listOf(true, false)) {
            var calls = 0
            try {
                PublicResearch.lookup("research solar", { false }, { now }, { _, guard ->
                    calls++
                    if (stop) guard() else throw CancellationException("cancelled")
                    rss()
                }, { !stop || calls == 0 })
                fail("expected cancellation")
            } catch (_: CancellationException) { assertEquals(1, calls) }
        }
    }
}

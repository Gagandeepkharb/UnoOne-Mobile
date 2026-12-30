package com.unoone.agent.localbrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM parser tests for [RAGManager.parseDuckDuckGoHtml] — no network, no device.
 * Verifies attributed results (title, URL, snippet, domain) and graceful degradation when
 * DDG markup changes or is empty.
 */
class RAGManagerTest {

    private val sampleHtml = """
        <div class="result results_links results_links_deep web-result ">
          <h2 class="result__title"><a class="result__a" rel="nofollow" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage&amp;rut=abc">Example Page Title</a></h2>
          <a class="result__snippet" rel="nofollow" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage">This is the <b>snippet</b> text &amp; more</a>
        </div>
        <div class="result results_links results_links_deep web-result ">
          <h2 class="result__title"><a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fnews.org%2Fstory">News Org Story</a></h2>
          <a class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fnews.org%2Fstory">A second result snippet</a>
        </div>
    """.trimIndent()

    @Test
    fun parsesAttributedResultsWithTitleUrlSnippetDomain() {
        val results = RAGManager.parseDuckDuckGoHtml(sampleHtml, maxResults = 3)
        assertEquals(2, results.size)

        val first = results[0]
        assertEquals("Example Page Title", first.title)
        assertEquals("https://example.com/page", first.url)
        assertEquals("example.com", first.domain)
        assertTrue(first.snippet.contains("snippet text"))
        // HTML entities + tags are cleaned in the snippet.
        assertTrue(first.snippet.contains("& more"))
        assertTrue(!first.snippet.contains("<b>"))
    }

    @Test
    fun decodesUddgRedirectToRealUrl() {
        val results = RAGManager.parseDuckDuckGoHtml(sampleHtml, maxResults = 3)
        assertEquals("https://news.org/story", results[1].url)
        assertEquals("news.org", results[1].domain)
    }

    @Test
    fun respectsMaxResultsLimit() {
        val results = RAGManager.parseDuckDuckGoHtml(sampleHtml, maxResults = 1)
        assertEquals(1, results.size)
    }

    @Test
    fun returnsEmptyOnUnrecognizedMarkup() {
        // If DDG changes their markup, the parser must return nothing (caller surfaces "no results"),
        // never throw or return garbage.
        val results = RAGManager.parseDuckDuckGoHtml("<html><body>totally unrelated markup</body></html>", 3)
        assertTrue(results.isEmpty())
    }

    @Test
    fun formatResultsIsAttributedAndIndexed() {
        val results = RAGManager.parseDuckDuckGoHtml(sampleHtml, 3)
        val formatted = RAGManager.formatResults("test", results)
        assertTrue(formatted.contains("[1] Example Page Title"))
        assertTrue(formatted.contains("URL: https://example.com/page"))
        assertTrue(formatted.contains("example.com"))
    }

    // 2026-11-15 owner: in-depth research lane (web_research) — page-text extraction laws.

    @Test
    fun extractReadableFromHtmlReturnsTitlePlusBodyAndCaps() {
        val html = "<html><head><title>Alpha</title></head><body>" +
            "<script>ignore()</script><style>.x{}</style>" +
            "<p>" + "Real content words. ".repeat(40) + "</p></body></html>"
        val text = RAGManager.extractReadableFromHtml(html, 200)!!
        assertTrue(text.startsWith("Alpha."))
        assertTrue(text.contains("Real content words"))
        assertTrue(text.length <= 201)
        assertTrue(text.endsWith("…") || text.length == 200)
    }

    @Test
    fun extractReadableFromHtmlRejectsThinJsOnlyPages() {
        assertNull(RAGManager.extractReadableFromHtml("<html><body id=app></body></html>"))
        assertNull(RAGManager.extractReadableFromHtml("<html><script>var x=1;</script></html>"))
    }

    @Test
    fun extractReadableFromHtmlDecodesEntitiesWithoutTags() {
        val html = "<html><head><title>Q&amp;A</title></head><body>" +
            "<p>Company profit &amp; loss figures rose 10% this quarter</p>" +
            "<p>Additional detail sentence follows to pass the readability floor threshold check.</p></body></html>"
        val text = RAGManager.extractReadableFromHtml(html)!!
        assertNotNull(text)
        assertTrue(text.contains("Q&A"))
        assertTrue(text.contains("profit &amp; loss".replace("&amp;", "&")))
    }
    // 2026-11-15 owner: Research Brief key-finding extraction (deterministic, order-preserving).
    @Test
    fun keyFindingsPickQueryRelevantSentencesInPageOrder() {
        val page = "Rainfall in the region is highest in July. " +
            "Solar panel efficiency improved across the market. " +
            "Prices for panels dropped sharply. " +
            "Local sports fixtures continue this weekend."
        val f = RAGManager.keyFindings("solar panel efficiency", page)
        assertEquals(listOf("Solar panel efficiency improved across the market.", "Prices for panels dropped sharply."), f)
    }

    @Test
    fun keyFindingsReturnEmptyWithoutOverlapOrBlankPage() {
        assertTrue(RAGManager.keyFindings("quantum entanglement", "Random unrelated text about cooking pasta at home tonight.").isEmpty())
        assertTrue(RAGManager.keyFindings("anything", "").isEmpty())
        assertTrue(RAGManager.keyFindings("ab", "ab ab ab. Something about the ab token here but two letters only.").isEmpty())
    }

    // 2026-11-15 owner (live failure: news asks returned outlet names, not stories) —
    // news lane: real-headline extraction from Google News RSS.

    @Test
    fun parseNewsHeadlinesExtractsStripsSourceAndDedupes() {
        val xml = "<rss><channel>" +
            "<item><title><![CDATA[Battery-swap deal reshapes electric two-wheelers - Reuters]]></title></item>" +
            "<item><title>Rescue efforts continue after earthquake - CNN</title></item>" +
            "<item><title>Battery-swap deal reshapes electric two-wheelers - Reuters</title></item>" + // dup
            "<item><title><![CDATA[Rainfall doubles city&apos;s yearly record - News9]]></title></item>" +
            "<item><title>Top</title></item>" + // too short → dropped
            "</channel></rss>"
        val titles = RAGManager.parseNewsHeadlines(xml)
        assertEquals(3, titles.size)
        assertTrue(titles.none { it.contains("Reuters") || it.contains("CNN") })
        assertTrue(titles.all { it.length >= 10 })
        assertTrue(titles[2].contains("city's yearly record"))
    }

    @Test
    fun parseNewsHeadlinesRespectsMaxAndReturnsEmptyWithoutItems() {
        val xml = (1..8).joinToString("") { "<item><title>Story number $it with plenty of words</title></item>" }
        assertEquals(6, RAGManager.parseNewsHeadlines(xml).size)
        assertTrue(RAGManager.parseNewsHeadlines("<rss><channel></channel></rss>").isEmpty())
    }

    @Test
    fun isNewsAskCoversNewsPhrasingNotGenericSearch() {
        assertTrue(RAGManager.isNewsAsk("what is the current news"))
        assertTrue(RAGManager.isNewsAsk("top news headlines"))
        assertTrue(RAGManager.isNewsAsk("breaking news about cricket"))
        assertTrue(!RAGManager.isNewsAsk("best price of rice cooker"))
        assertTrue(!RAGManager.isNewsAsk("weather in delhi"))
    }
}

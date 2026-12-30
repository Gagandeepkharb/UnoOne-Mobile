package com.unoone.agent.localbrain
import org.junit.Assert.*
import org.junit.Test
class LookupEvidenceTest {
    @Test fun boundaryAndAttribution() {
        for (q in listOf("newsletter", "the newspaper stand", "breaking bad episodes", "breaking a habit", "stockholm", "my credit score", "my test score")) {
            assertFalse(q,RAGManager.isNewsAsk(q)); assertNotEquals(q,"web_search",RuleBasedParser.parse(q)?.tool)
        }
        for(q in listOf("current news","latest headlines","breaking news","top stories")) assertTrue(q,RAGManager.isNewsAsk(q))
        val xml="<item><title>Spacecraft reaches orbit - Example News</title></item>"
        assertEquals("Spacecraft reaches orbit - Example News", RAGManager.parseNewsHeadlines(xml,6,true).single())
    }
    @Test fun nestedMetadataAndDifferentAttributeOrderStayWithResult() {
        val block = """<div class="result results_links"><a href="https://example.org/1" class="result__a">Title</a><div>site</div><a class="result__snippet">First fact</a></div>"""
        val next = block.replace("/1","/2").replace("First fact","Second fact")
        val got = RAGManager.parseDuckDuckGoHtml(block+block+next,3)
        assertEquals(listOf("First fact","Second fact"),got.map { it.snippet })
        assertEquals("https://example.org/2",got.last().url)
        assertTrue(RAGManager.parseDuckDuckGoHtml(block.replace("result results_links","result result--ad"),3).isEmpty())
    }
    @Test fun noFalseWordOverlapAndIndicText() {
        assertTrue(RAGManager.keyFindings("what is the stock", "The city of Stockholm lies on several islands.").isEmpty())
        val hindi="भारत की राजधानी नई दिल्ली है और यह एक बड़ा शहर है।"
        assertEquals(listOf(hindi),RAGManager.keyFindings("भारत",hindi))
    }
    @Test fun snippetOnlyIsNotAReadPage() {
        assertTrue(RAGManager.researchStatus(3,0).contains("extracts: 0 of 3"));assertTrue(RAGManager.researchStatus(3,2).contains("listings only: 1"))
        assertThrows(IllegalArgumentException::class.java){RAGManager.researchStatus(1,2)}
    }
    @Test fun googleAndSearchInsideQuerySurvive() {
        for ((command, target) in listOf("search for google store opening hours" to "google+store+opening+hours", "google opentable" to "opentable", "google search for museums" to "museums")) {
            val parsed = requireNotNull(RuleBasedParser.parse(command))
            assertEquals(command,"open_url",parsed.tool)
            assertTrue(command, parsed.args.toString().contains("?q=" + target))
        }
        val call = requireNotNull(RuleBasedParser.parse("search for Google research papers"))
        assertEquals("open_url",call.tool)
        assertTrue(call.args.toString().contains("google+research+papers"))
    }
}

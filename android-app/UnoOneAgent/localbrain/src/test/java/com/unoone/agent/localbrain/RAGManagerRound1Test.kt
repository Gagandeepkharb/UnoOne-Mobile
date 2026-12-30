package com.unoone.agent.localbrain

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale

/** Round 1 (2026-11-16): looped drain for every fetch lane + news edition from the device locale. */
class RAGManagerRound1Test {

    /** Mimics Android's HttpURLConnection stream: every read() returns at most [chunk] bytes. */
    private class TrickleStream(data: ByteArray, private val chunk: Int) : InputStream() {
        private val inner = ByteArrayInputStream(data)
        var reads = 0
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            reads++
            return inner.read(b, off, minOf(len, chunk))
        }
    }

    @Test fun `drain returns the whole body when the stream delivers small chunks`() {
        val body = ByteArray(100_000) { (it % 251).toByte() }
        val stream = TrickleStream(body, chunk = 1_300)
        val drained = RAGManager.drainBounded(stream, RAGManager.MAX_FETCH_BYTES)
        assertArrayEquals(body, drained)
        assertTrue("must have looped, not read once", stream.reads > 50)
    }

    @Test fun `drain stops at the cap and never over-reads`() {
        val body = ByteArray(10_000) { 7 }
        val drained = RAGManager.drainBounded(TrickleStream(body, 999), cap = 4_096)
        assertEquals(4_096, drained.size)
    }

    @Test fun `drain of an empty stream is empty`() {
        assertEquals(0, RAGManager.drainBounded(ByteArrayInputStream(ByteArray(0)), 1024).size)
    }

    @Test fun `a page delivered in chunks keeps text from the END of the body`() {
        val html = "<html><body><p>" + "Filler sentence number one is here. ".repeat(400) +
            "</p><p>The final paragraph mentions Kaziranga rhinos explicitly.</p></body></html>"
        val drained = String(RAGManager.drainBounded(TrickleStream(html.toByteArray(), 1_024), RAGManager.MAX_FETCH_BYTES))
        val readable = RAGManager.extractReadableFromHtml(drained, maxChars = 100_000)
        assertTrue(readable!!.contains("Kaziranga rhinos"))
    }

    @Test fun `indian english device gets the india edition`() {
        assertEquals("https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en",
            RAGManager.newsFeedUrl(null, Locale("en", "IN")))
    }

    @Test fun `hindi india device gets the hindi india edition and an encoded topic`() {
        assertEquals("https://news.google.com/rss/search?q=cricket+world+cup&hl=hi-IN&gl=IN&ceid=IN:hi",
            RAGManager.newsFeedUrl("cricket world cup", Locale("hi", "IN")))
    }

    @Test fun `us device is unchanged from the previous hardcoded edition`() {
        assertEquals("https://news.google.com/rss?hl=en-US&gl=US&ceid=US:en",
            RAGManager.newsFeedUrl(null, Locale.US))
    }

    @Test fun `drain gives up at the overall deadline and returns what arrived`() {
        var clock = 0L
        val slow = object : InputStream() {
            override fun read(): Int = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int { clock += 400; b[off] = 1; return 1 }
        }
        val drained = RAGManager.drainBounded(slow, cap = 1_000_000, deadlineMs = 2_000, nowMs = { clock })
        assertEquals(5, drained.size) // 5 reads × 400 ms reach the 2 s budget
    }

    @Test fun `the edition label is read from the url google actually served`() {
        // Verified live 2026-11-16 by an independent reviewer: en-DE is redirected to the US edition.
        assertEquals("US", RAGManager.servedEdition("https://news.google.com/rss?hl=en-US&gl=US&ceid=US:en"))
        assertEquals("IN", RAGManager.servedEdition("https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en"))
        assertEquals("FR", RAGManager.servedEdition("https://news.google.com/rss/search?q=x&hl=fr&gl=FR&ceid=FR%3Afr"))
        assertEquals("MX", RAGManager.servedEdition("https://news.google.com/rss?hl=es-419&gl=MX&ceid=MX:es-419"))
        assertEquals("IN", RAGManager.servedEdition("https://news.google.com/rss?gl=IN"))
        assertEquals("", RAGManager.servedEdition("https://news.google.com/rss"))
    }

    @Test fun `locale without a country falls back to the us english edition`() {
        assertEquals("en" to "US", RAGManager.newsEdition(Locale("en")))
        assertEquals("en" to "US", RAGManager.newsEdition(Locale.ROOT))
    }
}

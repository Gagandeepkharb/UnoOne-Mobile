package com.unoone.agent

import com.unoone.agent.ui.chat.speechChunks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins the Android port of the desktop chunked-TTS innovation (read-aloud agent lane). */
class SpeechChunksTest {

    @Test
    fun `short reply stays one chunk`() {
        assertEquals(listOf("Hello there."), speechChunks("Hello there."))
    }

    @Test fun unicodeIsNotSplitAtTheReadLimitOrWordBoundary() {
        val face = String(Character.toChars(0x1F603))
        val capped = speechChunks("a".repeat(2399) + face + "tail").joinToString("")
        assertEquals("a".repeat(2399), capped)
        val parts = speechChunks("a".repeat(139) + face + "tail".repeat(64))
        assertTrue(parts.none { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
    }

    @Test
    fun `blank reply produces no chunks`() {
        assertTrue(speechChunks("   \n ").isEmpty())
        assertTrue(speechChunks("").isEmpty())
    }

    @Test
    fun `long reply splits at sentence boundaries only`() {
        val s = "A".repeat(200) + ". " + "B".repeat(260) + "."
        val chunks = speechChunks(s)
        assertEquals(2, chunks.size)
        assertEquals("A".repeat(200) + ". " + "B".repeat(260) + ".", chunks.joinToString(" "))
    }

    @Test
    fun `no chunk exceeds maxChars`() {
        val s = (1..60).joinToString(" ") { "word$it " } + "final sentence."
        speechChunks(s).forEach { chunk ->
            assertTrue("chunk too long: ${chunk.length} — $chunk", chunk.length <= 280)
        }
    }

    @Test
    fun `oversized sentence hard-splits at word boundaries`() {
        val s = (1..40).joinToString(" ") { "token$it" } + "."
        val chunks = speechChunks(s)
        assertTrue(chunks.size >= 2)
        chunks.forEach { chunk -> assertTrue(chunk.length <= 280) }
        val rejoined = chunks.joinToString(" ").replace(Regex("\\s+"), " ")
        assertEquals(s.replace(Regex("\\s+"), " ").trim(), rejoined)
    }

    @Test
    fun `maxTotal caps very long text`() {
        val s = (1..200).joinToString(" ") { "$it." }
        val text = speechChunks(s).joinToString(" ")
        assertTrue(text.length <= 2400)
    }

    @Test
    fun `short sentences merge into one chunk`() {
        val a = speechChunks("First paragraph line.\nSecond paragraph line.")
        assertEquals(listOf("First paragraph line. Second paragraph line."), a)
    }

    @Test
    fun `paragraph breaks force a split when the merged size would exceed maxChars`() {
        val a = ("x".repeat(240) + ". " + "y".repeat(240) + ".").let { speechChunks(it) }
        assertEquals(2, a.size)
        a.forEach { chunk -> assertTrue("newline in chunk", !chunk.contains('\n')) }
    }
}
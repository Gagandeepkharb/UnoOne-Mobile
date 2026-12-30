package com.unoone.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechChunkerTest {
    @Test fun `sentences split at real boundaries`() {
        assertEquals(
            listOf("The weather is clear today.", "Rain arrives tomorrow evening."),
            SpeechChunker.split("The weather is clear today. Rain arrives tomorrow evening.")
        )
    }

    @Test fun `decimals and abbreviations do not split mid-sentence`() {
        assertEquals(
            listOf("It is 21.5 degrees outside, so take a jacket."),
            SpeechChunker.split("It is 21.5 degrees outside, so take a jacket.")
        )
    }

    @Test fun `a very long sentence is cut near the limit`() {
        val long = "word ".repeat(90).trim()
        val chunks = SpeechChunker.split(long)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= SpeechChunker.MAX_CHARS })
    }

    @Test fun `short and empty input`() {
        assertEquals(listOf("hi"), SpeechChunker.split("  hi "))
        assertEquals(emptyList<String>(), SpeechChunker.split("   "))
    }
    @Test fun `long opening and Hindi sentences start in short chunks`() {
        val text = "word ".repeat(30).trim()
        val chunks = SpeechChunker.split(text)
        assertTrue(chunks.first().length <= 72)
        assertEquals(text, chunks.joinToString(" "))
        assertEquals(listOf("आज सोमवार है।", "कल मंगलवार है।"), SpeechChunker.split("आज सोमवार है। कल मंगलवार है।"))
        val emoji = SpeechChunker.split("🚀".repeat(90))
        assertTrue(emoji.none { it.last().isHighSurrogate() })
    }
}

package com.unoone.agent

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.unoone.agent.ui.chat.assistantMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android port of the Power markdown-assistant-bubble innovation: rich text via AnnotatedString
 * only (no WebView, no HTML). Pins the exact spans and plain-text output.
 */
class ChatAssistantMarkdownTest {

    @Test
    fun `bold span renders bold text without literal markers`() {
        val a = assistantMarkdown("keep **vital words** intact")
        assertEquals("keep vital words intact", a.text)
        val bold = a.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }
        assertTrue(bold.any { a.text.substring(it.start, it.end) == "vital words" })
    }

    @Test
    fun `inline code span renders monospace without backticks`() {
        val a = assistantMarkdown("run `ls -la` now")
        assertEquals("run ls -la now", a.text)
        val mono = a.spanStyles.filter { it.item.fontFamily == FontFamily.Monospace }
        assertTrue(mono.any { a.text.substring(it.start, it.end) == "ls -la" })
    }

    @Test
    fun `heading markers are stripped and heading text is bold`() {
        val a = assistantMarkdown("### Setup Steps\nplain line")
        assertFalse(a.text.contains('#'))
        assertTrue(a.text.startsWith("Setup Steps"))
        assertTrue(a.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
    }

    @Test
    fun `bullet lines render a real bullet with the same words`() {
        val a = assistantMarkdown("- first item\n- second item")
        assertEquals("• first item\n• second item", a.text)
    }

    @Test
    fun `fenced code block renders between markers with no fence lines`() {
        val a = assistantMarkdown("```\nprintln(1)\n```\nafter")
        assertFalse(a.text.contains("```"))
        assertTrue(a.text.contains("println(1)"))
        assertTrue(a.text.contains("after"))
    }

    @Test
    fun `unpaired markers stay literal`() {
        val a = assistantMarkdown("one ** two ` three")
        assertEquals("one ** two ` three", a.text)
    }

    @Test
    fun `unsupported single asterisks stay literal`() {
        val a = assistantMarkdown("5 * 6 * 7")
        assertEquals("5 * 6 * 7", a.text)
    }
}
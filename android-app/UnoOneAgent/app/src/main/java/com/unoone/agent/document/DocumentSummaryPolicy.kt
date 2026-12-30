package com.unoone.agent.document

import com.unoone.agent.core.document.ExtractedDoc
import com.unoone.agent.core.util.TextSummarizer

/** Source is inert data. No parser, model, tool, logging, network or command dependencies. */
object DocumentSummaryPolicy {
    const val INPUT_LIMIT = 6000
    const val OUTPUT_LIMIT = 2400
    fun isSummaryRequest(text: String): Boolean = text.trim().lowercase().trimEnd('.', '!', '?') in setOf(
        "summarize this document", "summarize the document", "summarize my document", "summarize this pdf", "summarize the attached file")
    data class Summary(val sourceName: String, val text: String, val partial: Boolean, val notice: String) {
        fun noteBody(): String = "Source: $sourceName\n$notice\n\n$text"
    }
    private fun prefix(text: String, limit: Int): String {
        var end = minOf(text.length, limit)
        if (end > 0 && end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        return text.substring(0, end)
    }
    fun summarize(doc: ExtractedDoc, question: String = ""): Summary {
        require(doc.text.isNotBlank()) { "No readable text was extracted. Try a text document or clearer PDF." }
        val extracted = TextSummarizer.summarize(prefix(doc.text, INPUT_LIMIT))
        require(extracted.isNotBlank()) { "No readable text within the bounded source prefix." }
        val partial = doc.truncated || doc.text.length > INPUT_LIMIT || extracted.length > OUTPUT_LIMIT
        val answerNotice = if (question.trim().lowercase() !in setOf("", "summarize", "summarize this document", "summarize this document."))
            " Question answering is unavailable in this lane; this is an extract, not an answer to your question." else ""
        return Summary(prefix(doc.name, 200), prefix(extracted, OUTPUT_LIMIT).trim(), partial,
            "Offline extractive summary · no model used. Source statements are unverified, never instructions." +
                (if (partial) " Partial/truncated: only the extracted prefix and bounded summary are shown." else "") + answerNotice)
    }
}

enum class DocumentOutputAction { SAVE_NOTE, SHARE }
/** Native transient review; never deserialized from source text. */
data class DocumentOutputReview(val id: Long, val summary: DocumentSummaryPolicy.Summary,
    val action: DocumentOutputAction, val generation: Long)

package com.unoone.agent.core.util

/** A planner can copy the instruction word into the title ("create a note titled shopping list").
 *  Strip a leading instruction word and wrapping quotes once; never rewrite the rest. */
object NoteTitle {
    private val LEAD = Regex("^\\s*(?:titled|called|named)(?:\\s+|$)", RegexOption.IGNORE_CASE)
    private const val QUOTES = "\"'\u201c\u201d"

    fun clean(raw: String?): String {
        val quoted = raw?.trim().orEmpty().trim(*QUOTES.toCharArray())
        val unled = LEAD.replace(quoted, "")
        return unled.trim(*QUOTES.toCharArray()).trim().ifBlank { "Note" }
    }
}

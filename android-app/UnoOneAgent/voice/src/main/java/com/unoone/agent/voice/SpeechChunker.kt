package com.unoone.agent.voice

/** Splits a reply into speakable chunks so the first audio starts after one short sentence
 *  instead of after the whole answer. Pure and unit-tested; punctuation is kept for prosody. */
object SpeechChunker {
    const val MAX_CHARS = 160

    fun split(text: String): List<String> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return emptyList()
        val sentences = mutableListOf<String>()
        val enders = charArrayOf('.', '!', '?', ';', '…', '।', '॥', '。', '！', '？')
        val sb = StringBuilder()
        for (i in clean.indices) {
            sb.append(clean[i])
            val c = clean[i]
            val atBoundary = c in enders && (i + 1 == clean.length || clean[i + 1] == ' ')
            if (atBoundary) { sentences += sb.toString().trim(); sb.clear() }
        }
        if (sb.isNotBlank()) sentences += sb.toString().trim()
        // Only shorten the opening. Later chunks can use the full synthesis budget.
        val result = mutableListOf<String>()
        for (sentence in sentences) {
            var rest = sentence
            while (rest.isNotEmpty()) {
                val limit = if (result.isEmpty()) 72 else MAX_CHARS
                if (rest.length <= limit) {
                    result += rest
                    break
                }
                val space = rest.lastIndexOf(' ', limit)
                val cut = when {
                    space > 0 -> space
                    rest[limit].isLowSurrogate() -> limit - 1
                    else -> limit
                }
                result += rest.take(cut)
                rest = rest.drop(cut).trimStart()
            }
        }
        return result
    }
}

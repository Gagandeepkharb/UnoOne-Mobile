package com.unoone.agent.core.document

import java.io.InputStream

/**
 * C8: real plain-text / CSV extraction — reads the stream as UTF-8. CSV is returned verbatim (its
 * rows/columns are text the brain reads directly; no half-baked cell parser). No dummies: this is
 * the actual decoded stream, capped to [maxChars] to fit the brain's context window.
 */
object PlainTextExtractor {
    /** C8: shared cap for every extractor — keeps the extracted body inside the brain's context window. */
    const val DEFAULT_MAX_CHARS = 6000

    data class Extraction(val text: String, val truncated: Boolean)

    fun extract(input: InputStream, maxChars: Int = DEFAULT_MAX_CHARS): String =
        extractBounded(input, maxChars).text

    fun extractBounded(input: InputStream, maxChars: Int = DEFAULT_MAX_CHARS,
        checkCancelled: () -> Unit = {}): Extraction {
        require(maxChars in 1..1_000_000)
        val text = StringBuilder()
        input.bufferedReader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(minOf(2048, maxChars + 1))
            while (text.length <= maxChars) {
                checkCancelled()
                val n = reader.read(buffer, 0, minOf(buffer.size, maxChars + 1 - text.length))
                if (n < 0) break
                if (n > 0) text.append(buffer, 0, n)
            }
        }
        return Extraction(cap(text.toString(), maxChars), text.length > maxChars)
    }

    /** Do not split a UTF-16 surrogate pair at the context boundary. */
    fun cap(text: String, maxChars: Int): String {
        require(maxChars >= 0)
        if (text.length <= maxChars) return text
        val end = if (maxChars > 0 && text[maxChars - 1].isHighSurrogate() && text[maxChars].isLowSurrogate()) maxChars - 1 else maxChars
        return text.take(end)
    }
}

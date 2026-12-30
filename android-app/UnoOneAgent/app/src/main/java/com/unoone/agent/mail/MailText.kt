package com.unoone.agent.mail

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.text.BreakIterator
import java.util.Base64
import java.util.Locale

/** No rendering, network, interpreter, model or Android span handling. The result is inert text. */
internal object MailText {
    fun decode(raw: String, part: MailParts.Text): String? {
        if (raw.length > 131072 || part.charset.length !in 1..64) return null
        return try {
            val bytes = when (part.encoding.trim().lowercase(Locale.ROOT)) {
                "7bit", "8bit", "binary" -> raw.toByteArray(Charsets.ISO_8859_1)
                "quoted-printable" -> quoted(raw)
                "base64" -> Base64.getDecoder().decode(raw.filterNot { it in " \r\n\t" })
                else -> return null
            }
            val label = part.charset.trim().removeSurrounding("\"").trim()
            val charset = when (label.lowercase(Locale.ROOT)) {
                "utf8", "utf_8" -> Charsets.UTF_8
                "cp1252", "windows1252" -> Charset.forName("windows-1252")
                else -> Charset.forName(label)
            }
            val decoded = charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            val visible = if (part.html) plain(decoded) else decoded
            val clean = MailReader.clean(visible, visible.length)
            if (clean.isBlank()) null else MailAsk.safeSubject(clean)
        } catch (_: IllegalArgumentException) { null }
          catch (_: java.nio.charset.CharacterCodingException) { null }
    }

    private fun quoted(raw: String): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            val c = raw[i++]
            when {
                c == '=' && raw.getOrNull(i) in listOf(' ', '\t', '\r', '\n') -> {
                    // Transport padding after a soft break; never swallow a dangling '='.
                    while (raw.getOrNull(i) == ' ' || raw.getOrNull(i) == '\t') i++
                    if (raw.getOrNull(i) == '\r') i++
                    require(raw.getOrNull(i) == '\n')
                    i++
                }
                c != '=' -> out.write(c.code)
                else -> {
                    require(i + 1 < raw.length)
                    out.write(raw[i].digitToInt(16) * 16 + raw[i + 1].digitToInt(16))
                    i += 2
                }
            }
        }
        return out.toByteArray()
    }

    // One forward scan, no backtracking through hostile markup. Skip all attributes and active blocks.
    private fun plain(html: String): String {
        val result = StringBuilder()
        var i = 0
        val skipped = mutableListOf<String>()
        val hidden = setOf("head", "style", "script", "iframe", "svg", "template", "object", "noscript", "title", "canvas", "math")
        val foreign = setOf("svg", "math")
        while (i < html.length) {
            val skip = skipped.lastOrNull()
            if (skip == "script" || skip == "style" || skip == "iframe" || skip == "title") {
                i = html.indexOf("</$skip", i, ignoreCase = true)
                require(i >= 0)
            }
            if (html.startsWith("<!--", i)) {
                val close = html.indexOf("-->", i + 4)
                require(close >= 0)
                i = close + 3
            } else if (html[i] == '<' && html.getOrNull(i + 1)?.let { it.isLetter() || it in "/!?" || (it.isWhitespace() && html.getOrNull(i + 2)?.isLetter() == true) } == true) {
                val start = ++i
                var quote: Char? = null
                while (i < html.length) {
                    val c = html[i++]
                    if (quote != null) { if (quote == c) quote = null }
                    else if (c == '\'' || c == '"') quote = c
                    else if (c == '>') break
                }
                require(html[i - 1] == '>' && quote == null)
                val markup = html.substring(start, i - 1).trim()
                val closing = markup.startsWith('/')
                val tag = markup.removePrefix("/").takeWhile { !it.isWhitespace() && it != '/' }.lowercase(Locale.ROOT)
                when {
                    closing && tag == skip -> skipped.removeAt(skipped.lastIndex)
                    !closing && tag in hidden && !(tag in foreign && markup.endsWith('/')) -> {
                        require(skipped.size < 32)
                        skipped.add(tag)
                    }
                }
                result.append(' ')
            } else {
                if (skip == null) result.append(html[i])
                i++
            }
        }
        require(skipped.isEmpty())
        return Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});").replace(result) { match ->
            val name = match.groupValues[1]
            when (name) {
                "ndash" -> "–"; "mdash" -> "—"; "hellip" -> "…"; "copy" -> "©"
                "lsquo" -> "‘"; "rsquo" -> "’"; "ldquo" -> "“"; "rdquo" -> "”"
                "amp", "AMP" -> "&"; "lt" -> "<"; "gt" -> ">"; "nbsp" -> " "; "quot" -> "\""; "apos" -> "'"
                else -> {
                    val n = if (name.startsWith("#x", true)) name.drop(2).toInt(16) else name.removePrefix("#").toIntOrNull()
                    if (n != null && n in 1..0x10ffff && n !in 0xd800..0xdfff) String(Character.toChars(n)) else match.value
                }
            }
        }
    }

    fun clip(text: String, max: Int): String = if (text.length <= max) text else
        text.take(max - 1).trimEnd { it.isHighSurrogate() } + "…"

    // Character pairs also cover scripts with no whitespace. Prefer topical, recurring details,
    // but preserve the source order and avoid selecting a repeated sentence twice.
    private fun grams(s: String): Set<String> = s.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.windowed(2).toSet()

    fun summary(body: String, subject: String): String {
        val sample = clip(body, 16000)
        val boundaries = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(sample) }
        val sentences = mutableListOf<String>()
        var start = boundaries.first()
        while (sentences.size < 100) {
            val end = boundaries.next()
            if (end == BreakIterator.DONE) break
            val sentence = sample.substring(start, end).trim()
            if (sentence.isNotBlank()) sentences += clip(sentence, 260)
            start = end
        }
        val unique = sentences.distinct()
        if (unique.isEmpty()) return clip(body, 260)
        val topic = grams(subject)
        val vectors = unique.map(::grams)
        val counts = vectors.flatten().groupingBy { it }.eachCount()
        val ranked = unique.indices.sortedByDescending { i ->
            val v = vectors[i]
            val topical = v.count { it in topic }.coerceAtMost(12)
            val recurring = v.count { (counts[it] ?: 0) > 1 }.coerceAtMost(16)
            topical * 3 + recurring + (if (unique[i].any { it.isDigit() }) 6 else 0) +
                (if (unique[i].length >= 20) 4 else 0) + (if (i == 0) 3 else 0)
        }
        return ranked.take(3).sorted().joinToString(" … ") { unique[it] }
    }
}

package com.unoone.agent.research

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.net.URI
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

internal object Evidence {
    data class Headline(val title: String, val publisher: String, val link: String, val time: Instant, val preferred: Boolean)
    data class Intro(val title: String, val extract: String, val link: String, val rank: Int)

    private val separators = Regex("""[\s\p{Cc}\p{Cf}]+""")
    private val words = Regex("""[\p{L}\p{M}\p{N}]+""")
    private val skip = setOf("on", "a", "the", "and", "in", "of", "to", "for", "from", "about", "with", "what", "is", "how", "are", "why", "does", "an", "s")
    private fun clean(value: String) = value.replace(separators, " ").trim()
    fun terms(value: String) = words.findAll(value.lowercase(Locale.ROOT)).map { it.value }.filterNot { it in skip }.toSet()
    private fun matches(topic: Set<String>, content: Set<String>) = topic.count { it in content } * 3 >= topic.size * 2
    private fun host(link: String): String? = runCatching {
        val uri = URI(link)
        require(uri.scheme == "https" && uri.userInfo == null && uri.port == -1)
        uri.host.lowercase(Locale.ROOT)
    }.getOrNull()

    fun background(json: String, topic: Set<String>): List<Intro> {
        val root = Json.parseToJsonElement(json).jsonObject
        require("error" !in root && ("query" in root || "batchcomplete" in root))
        return root["query"]?.jsonObject?.get("pages")?.jsonArray.orEmpty().mapNotNull { row ->
            val page = row.jsonObject
            if (page["pageprops"]?.jsonObject?.containsKey("disambiguation") == true) return@mapNotNull null
            val id = page["pageid"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } ?: return@mapNotNull null
            val title = clean(page["title"]?.jsonPrimitive?.content.orEmpty())
            val raw = clean(page["extract"]?.jsonPrimitive?.content.orEmpty())
            if (title.length !in 1..160 || raw.length < 35 || !matches(topic, terms("$title $raw"))) return@mapNotNull null
            if (topic.none { it in terms(title) } || raw.contains("may refer to:", true)) return@mapNotNull null
            val extract = if (raw.length <= 420) raw else {
                val end = raw.lastIndexOf(". ", 419)
                if (end > 60) raw.take(end + 1) else raw.take(417).substringBeforeLast(' ') + "…"
            }
            Intro(title, extract, "https://en.wikipedia.org/?curid=$id", page["index"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE)
        }.sortedBy { it.rank }
    }

    fun headlines(xml: String, topic: Set<String>, now: Instant): List<Headline> {
        val candidates = mutableListOf<Headline>()
        // Parse already-decoded text, never a URL or byte stream with an alternate declared encoding.
        require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true))
        val handler = object : DefaultHandler() {
            var depth = 0
            var channel = false
            var item = false
            val fields = mutableMapOf<String, String>()
            val text = StringBuilder()
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource = error("External reference")
            override fun startElement(uri: String?, localName: String?, qName: String, attrs: Attributes) {
                depth++
                require(depth <= 16)
                when (depth) {
                    1 -> require(qName == "rss")
                    2 -> { require(qName == "channel"); channel = true }
                    3 -> { item = qName == "item"; fields.clear() }
                    4 -> if (item) {
                        text.setLength(0)
                        if (qName == "source") fields["origin"] = attrs.getValue("url").orEmpty()
                    }
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (depth == 4 && item) text.append(ch, start, length)
            }
            override fun endElement(uri: String?, localName: String?, qName: String) {
                if (depth == 4 && item && qName in setOf("title", "source", "pubDate", "link")) fields[qName] = clean(text.toString())
                if (depth == 3 && item) parseItem(fields, topic, now)?.let { candidates += it }
                depth--
            }
        }
        SAXParserFactory.newInstance().newSAXParser().parse(InputSource(StringReader(xml.removePrefix("\uFEFF"))), handler)
        require(handler.channel)
        val chosen = mutableListOf<Headline>()
        val sorted = candidates.sortedWith(compareByDescending<Headline> { it.time.epochSecond / 86400 }
            .thenByDescending { it.preferred }.thenByDescending { it.time })
        for (candidate in sorted) {
            val tokens = terms(candidate.title)
            if (chosen.any {
                    val other = terms(it.title)
                    it.link == candidate.link || tokens.intersect(other).size * 5 >= maxOf(tokens.size, other.size) * 4
                }) continue
            chosen += candidate
            if (chosen.size == 3) break
        }
        return chosen
    }

    /** Similar wording plus an explicit correction signal warrants caution, not an inferred verdict. */
    fun caution(rows: List<Headline>): String? {
        val correction = Regex("""(?i)\b(?:not|denies|denied|false|refutes|corrects|correction|clarifies|misleading|disputes)\b""")
        for (i in rows.indices) for (j in i + 1 until rows.size) {
            val a = rows[i].title; val b = rows[j].title
            val shared = terms(a).intersect(terms(b)).count { it.length >= 4 }
            if (shared >= 2 && correction.containsMatchIn(a) != correction.containsMatchIn(b))
                return "Possible disagreement or correction. Check the original reports before relying on these headlines."
        }
        return null
    }

    private fun parseItem(fields: Map<String, String>, topic: Set<String>, now: Instant): Headline? {
        val publisher = fields["source"] ?: return null
        val title = fields["title"]?.removeSuffix(" - $publisher")?.trim() ?: return null
        val link = fields["link"] ?: return null
        if (publisher.length !in 1..90 || title.length !in 6..280 || !matches(topic, terms(title))) return null
        if (link.length > 4096 || host(link) != "news.google.com" || !link.startsWith("https://news.google.com/rss/articles/")) return null
        val date = fields["pubDate"] ?: return null
        val time = runCatching { ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull() ?: return null
        if (time > now || time < now.minusSeconds(7 * 86400L)) return null
        val origin = host(fields["origin"].orEmpty()).orEmpty()
        val preferred = listOf("gov.in", "nic.in", "rbi.org.in", "sebi.gov.in", "who.int", "un.org").any {
            origin == it || origin.endsWith(".$it")
        }
        return Headline(title, publisher, link, time, preferred)
    }
}

package com.unoone.agent.mail

import java.util.Locale

/** Display-only output; never a command, URL or reply target. */
class MailDetail(val display: String, val available: Boolean) {
    internal companion object {
        private const val LIMIT = 131072
        private val prefix = Regex("^\\* +[0-9]+ +FETCH +", RegexOption.IGNORE_CASE)

        /** Match top-level attributes only. Quoted strings and literals can themselves contain fake UID fields. */
        private fun fetch(session: MailReader.Session, uid: Long, request: String, attribute: String): Any? {
            val reply = session.command("UID FETCH $uid (UID $request)", LIMIT)
            if (!reply.ok) return null
            return reply.untagged.mapNotNull { line ->
                val start = prefix.find(line)?.value?.length ?: return@mapNotNull null
                val fields = Values(line, start).read()
                require(fields.size % 2 == 0)
                val pairs = fields.chunked(2)
                // A full section may be returned without <0>. Never accept another origin,
                // another section or ambiguous duplicates. lookup also checks exact octets.
                val id = pairs.singleOrNull { it[0] == Key("UID") }?.get(1)
                if (id != Key(uid.toString())) return@mapNotNull null
                val expected = attribute.removeSuffix("<0>")
                val entry = pairs.singleOrNull {
                    val key = (it[0] as? Key)?.name
                    key == attribute || key == expected
                } ?: return@mapNotNull null
                entry[1]
            }.singleOrNull()
        }

        fun lookup(session: MailReader.Session, ask: MailAsk.Ask, items: List<MailItem>, capped: Boolean): MailDetail {
            val who = ask.from
            val matches = items.filter { item ->
                when {
                    who == null -> true
                    '@' in who -> item.fromAddress.equals(who, true)
                    else -> listOf(item.fromName, item.fromAddress.substringBefore('@')).any { name ->
                        name.equals(who, true) || name.split(' ', '.', '_', '-').any { it.equals(who, true) }
                    }
                }
            }
            val scope = if (who == null) "" else "In the last ${ask.days} days${if (capped) ", newest ${MailReader.MAX_MESSAGES} search results only" else ""}: "
            if (matches.isEmpty()) return MailDetail(scope + "No clear sender match. Try an exact email address.", false)
            if (who != null && (matches.any { !MailProviders.isAddress(it.fromAddress) } || matches.distinctBy { it.fromAddress }.size > 1)) {
                return MailDetail(scope + "Sender unclear. Please use the exact email address.", false)
            }
            val item = matches.maxBy { it.uid }
            val sender = if (item.fromName.isBlank() || item.fromAddress.isBlank()) item.sender else "${item.sender} <${item.fromAddress}>"
            val date = java.time.Instant.ofEpochMilli(item.at).atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("d MMM uuuu HH:mm z",Locale.ENGLISH))
            val head = scope + "Most recently added to this inbox from $sender — ${MailAsk.safeSubject(item.subject)}. Inbox date: $date."
            val structure = try { fetch(session, item.uid, "BODYSTRUCTURE", "BODYSTRUCTURE") as? List<*> }
                catch (_: IllegalArgumentException) { null }
            val plan = structure?.let { MailParts.inspect(it) }
                ?: return MailDetail("$head\nMessage structure unavailable or unsupported. I couldn't verify attachments or read the text.", false)
            val files = if (plan.files.isEmpty()) "No attachments identified." else
                "Attachment metadata (${plan.files.size}): " + plan.files.take(6).joinToString("; ") +
                    if (plan.files.size > 6) "; and ${plan.files.size - 6} more." else "."
            if (ask.detail == MailAsk.Detail.ATTACHMENTS) return MailDetail("$head\n$files", true)
            val part = plan.text ?: return MailDetail("$head\nNo supported inline text.\n$files", false)
            if (part.size !in 1L..LIMIT.toLong()) return MailDetail("$head\nText is empty or exceeds the 128 KiB read limit.\n$files", false)
            val raw = try { fetch(session, item.uid, "BODY.PEEK[${part.section}]<0.$LIMIT>", "BODY[${part.section}]<0>") as? String }
                catch (_: IllegalArgumentException) { null }
            val body = raw?.takeIf { it.length.toLong() == part.size }?.let { MailText.decode(it, part) }
                ?: return MailDetail("$head\nText incomplete, empty, or in an unsupported format or encoding.\n$files", false)
            val summary = ask.detail == MailAsk.Detail.SUMMARY
            val content = if (summary) MailText.summary(body, item.subject) else MailText.clip(body, 2200)
            val label = if (summary) "Summary (selected excerpts)" else "Message text"
            return MailDetail("$head\n${label} (possible codes masked): “$content”\n$files", true)
        }
    }

    // Preserve atom vs quoted/literal distinctions for FETCH keys, UID and section data.
    private data class Key(val name: String)

    /** Bounded IMAP list parser. Session frames Base64-escaped counted octets with SOH/STX. */
    private class Values(private val source: String, private var i: Int) {
        private var left = 1800
        fun read(): List<*> {
            val result = value(0) as? List<*> ?: throw IllegalArgumentException()
            while (source.getOrNull(i) == ' ') i++
            require(i == source.length)
            return result
        }
        private fun value(depth: Int): Any? {
            require(depth <= 14 && --left >= 0 && i < source.length)
            return when (source[i++]) {
                '(' -> {
                    val children = mutableListOf<Any?>()
                    while (true) {
                        while (source.getOrNull(i) == ' ') i++
                        if (source.getOrNull(i) == ')') { i++; break }
                        children.add(value(depth + 1))
                        require(source.getOrNull(i) == ')' || source.getOrNull(i) == ' ' ||
                            (source.getOrNull(i) == '(' && children.last() is List<*>))
                    }
                    children
                }
                '"' -> buildString {
                    while (true) {
                        require(i < source.length)
                        val c = source[i++]
                        if (c == '"') break
                        require(c.code >= 32)
                        if (c == '\\') {
                            require(source.getOrNull(i) == '\\' || source.getOrNull(i) == '"')
                            append(source[i++])
                        } else append(c)
                    }
                }
                '\u0001' -> {
                    val end = source.indexOf('\u0002', i)
                    require(end >= i)
                    val bytes = java.util.Base64.getDecoder().decode(source.substring(i, end))
                    i = end + 1
                    String(bytes, Charsets.ISO_8859_1)
                }
                else -> {
                    val start = --i
                    while (i < source.length && source[i] !in " ()\"" && source[i].code > 31) i++
                    require(i > start)
                    val atom = source.substring(start, i)
                    if (depth == 1) Key(atom.uppercase(Locale.ROOT)) else atom.takeUnless { it.equals("NIL", true) }
                }
            }
        }
    }
}

internal class MailParts private constructor() {
    data class Text(val section: String, val charset: String, val encoding: String, val html: Boolean, val size: Long)
    var text: Text? = null
        private set
    val files = mutableListOf<String>()
    private var remaining = 64

    companion object {
        fun inspect(tree: List<*>): MailParts? = try { MailParts().apply { visit(tree, "", true) } }
            catch (_: IllegalArgumentException) { null }
    }

    private fun List<*>.string(index: Int) = (getOrNull(index) as? String)?.lowercase(Locale.ROOT)
    private fun params(value: Any?): Map<String, String> {
        if (value == null) return emptyMap()
        require(value is List<*> && value.size % 2 == 0)
        return value.chunked(2).associate { pair ->
            val key = pair.string(0); val data = pair[1]
            require(key != null && data is String && data.length <= 1024)
            key to data
        }
    }

    private fun visit(node: List<*>, path: String, eligible: Boolean) {
        require(--remaining >= 0)
        val children = node.takeWhile { it is List<*> }
        val multi = children.isNotEmpty()
        val type = if (multi) "multipart" else requireNotNull(node.string(0))
        val subtype = requireNotNull(node.string(if (multi) children.size else 1))
        require(type.length in 1..64 && subtype.length in 1..64)
        require(multi || node.size >= (if (type == "text") 8 else 7))
        val attributes = params(node.getOrNull(if (multi) children.size + 1 else 2))
        val dispositionIndex = when {
            multi -> children.size + 2
            type == "text" -> 9
            type == "message" && subtype == "rfc822" -> 11
            else -> 8
        }
        val disposition = node.getOrNull(dispositionIndex)
        require(disposition == null || disposition is List<*>)
        val disp = disposition as? List<*>
        val keys = params(disp?.getOrNull(1))
        val filename = (keys["filename"] ?: attributes["name"])?.let { MailReader.clean(MailReader.decodeWords(it), 90) }
        val named = (keys.keys + attributes.keys).any { it.startsWith("filename") || it.startsWith("name") }
        if (named || (disp != null && disp.string(0) != "inline") || (!multi && type != "text" && disp == null)) {
            files += MailAsk.safeSubject(filename.orEmpty().ifBlank { "unnamed" }) + " (${MailReader.clean("$type/$subtype", 72)})"
            return
        }
        if (multi) {
            children.forEachIndexed { index, child ->
                val section = if (path.isEmpty()) "${index + 1}" else "$path.${index + 1}"
                val allowed = subtype == "alternative" || (index == 0 && subtype in setOf("mixed", "related", "signed"))
                visit(child as List<*>, section, eligible && allowed)
            }
        } else if (eligible && type == "text" && subtype in setOf("plain", "html")) {
            val size = requireNotNull(node.string(6)?.toLongOrNull())
            val candidate = Text(path.ifEmpty { "1" }, attributes["charset"] ?: "UTF-8", requireNotNull(node.string(5)), subtype == "html", size)
            if (text == null || (text?.html == true && !candidate.html)) text = candidate
        }
    }
}

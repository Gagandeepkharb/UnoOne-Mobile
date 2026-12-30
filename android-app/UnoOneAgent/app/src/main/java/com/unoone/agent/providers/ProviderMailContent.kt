package com.unoone.agent.providers

import kotlinx.serialization.json.*
import java.util.Base64

/** Bounded plain-text MIME support. Mail is untrusted source material, never an instruction,
 * recipient grant or send approval. Unsupported MIME remains honestly unavailable/uncertain.
 */
internal object ProviderMailContent {
    data class Selected(val account: String, val folder: String, val id: String, val thread: String,
        val messageId: String, val references: String, val from: String, val subject: String,
        val body: String, val partial: Boolean)
    data class InboxRow(val id: String, val source: Selected?, val warning: String)
    data class Inbox(val account: String, val rows: List<InboxRow>, val more: Boolean, val readMs: Long)
    fun inboxIds(listing: JsonObject): List<String> {
        val rows = listing.array("messages")
        require(rows.size <= 5) { "Inbox read bound exceeded" }
        return rows.map { it.jsonObject.string("id").also(::identifier) }.also {
            require(it.distinct().size == it.size) { "Duplicate provider message IDs" }
        }
    }
    /** Only a native list row can select a message; neither model text nor a pasted ID can. */
    fun selectedInboxRow(inbox: Inbox, id: String, account: String): Selected {
        require(inbox.account == account) { "Account changed; refresh inbox" }
        val source = checkNotNull(inbox.rows.single { it.id == id }.source) { "Unreadable source" }
        require(source.account == account && source.id == id && source.folder == "INBOX")
        return source
    }
    private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    private fun quotedPrintable(value: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val s = value.replace("=\r\n", "").replace("=\n", "")
        var i = 0
        while (i < s.length) {
            if (s[i] == '=') { require(i + 2 < s.length); out.write(s.substring(i + 1, i + 3).toInt(16)); i += 3 }
            else { require(s[i].code <= 127); out.write(s[i++].code) }
            require(out.size() <= 1_048_576)
        }
        return out.toByteArray()
    }
    private fun decodedHeader(value: String): String {
        val words = Regex("=\\?UTF-8\\?([BQ])\\?([^?]*)\\?=", RegexOption.IGNORE_CASE)
        val joined = value.replace(Regex("(?<=\\?=)[ \\t]+(?==\\?)"), "")
        return words.replace(joined) { m ->
            utf8(if (m.groupValues[1].equals("B", true)) Base64.getDecoder().decode(m.groupValues[2])
            else quotedPrintable(m.groupValues[2].replace('_', ' ')))
        }
    }
    private fun mailboxes(value: String): List<String> = value.split(',').map { item ->
        val trimmed = item.trim()
        val mailbox = if ('<' in trimmed) {
            require(trimmed.count { it == '<' } == 1 && trimmed.endsWith('>'))
            trimmed.substringAfter('<').dropLast(1)
        } else trimmed
        address(mailbox); mailbox
    }
    private data class Plain(val headers: Map<String, String>, val body: String)
    private fun parse(raw: String): Plain {
        require(raw.toByteArray().size <= 1_048_576)
        val normalized = raw.replace("\r\n", "\n")
        val divider = normalized.indexOf("\n\n"); require(divider in 1..65536)
        val lines = normalized.substring(0, divider).replace(Regex("\n[ \\t]+"), " ").split('\n')
        val headers = linkedMapOf<String, String>()
        val unique = setOf("from", "to", "cc", "bcc", "subject", "message-id", "content-type", "content-transfer-encoding", "in-reply-to", "references")
        lines.forEach { line ->
            require(':' in line)
            val key = line.substringBefore(':').lowercase()
            if (key in unique) { require(key !in headers); headers[key] = line.substringAfter(':').trim() }
        }
        val type = headers["content-type"].orEmpty().lowercase()
        require(type.substringBefore(';').trim() == "text/plain")
        require(!type.contains("charset=") || Regex("charset=\"?utf-8\"?(?:;|$)").containsMatchIn(type))
        val body = normalized.substring(divider + 2)
        val decoded = when (headers["content-transfer-encoding"]?.lowercase()) {
            "base64" -> utf8(Base64.getMimeDecoder().decode(body))
            "quoted-printable" -> utf8(quotedPrintable(body))
            "7bit", "8bit", null -> body
            else -> error("Unsupported transfer encoding; reconcile manually")
        }
        return Plain(headers, decoded.replace("\r\n", "\n"))
    }
    fun verify(raw: String, draft: Draft, account: String, operation: String) {
        val actual = parse(raw); val h = actual.headers
        require(h["message-id"] == "<$operation@unoone.local>")
        require(mailboxes(h["from"].orEmpty()) == listOf(account))
        require(mailboxes(h["to"].orEmpty()).sorted() == draft.to.sorted())
        require(h["cc"].isNullOrBlank() && h["bcc"].isNullOrBlank())
        require(decodedHeader(h["subject"].orEmpty()) == draft.subject)
        require(actual.body == draft.body.replace("\r\n", "\n"))
        if (draft.reply != null) {
            require(h["in-reply-to"] == draft.reply.message_id && h["references"] == draft.reply.references)
        } else require(h["in-reply-to"].isNullOrBlank())
    }
    fun selected(account: String, folder: String, message: JsonObject): Selected {
        val payload = message["payload"]?.jsonObject ?: error("Message MIME unavailable")
        val headers = payload.array("headers").map { it.jsonObject }.groupBy { it.string("name").lowercase() }
        fun header(name: String): String { val values = headers[name].orEmpty(); require(values.size <= 1); return values.singleOrNull()?.string("value").orEmpty() }
        var nodes = 0; var partial = false
        val parts = mutableListOf<String>()
        fun visit(part: JsonObject, depth: Int) {
            require(depth <= 8 && ++nodes <= 64) { "MIME part bound exceeded" }
            val filename = part["filename"]?.jsonPrimitive?.content.orEmpty()
            val type = part["mimeType"]?.jsonPrimitive?.content.orEmpty()
            if (filename.isNotEmpty()) { partial = true; return }
            if (type == "text/plain") {
                val body = part["body"]?.jsonObject
                val data = body?.get("data")?.jsonPrimitive?.content
                if (data != null) { require(data.length <= 1_048_576); parts += utf8(Base64.getUrlDecoder().decode(data)) }
                else partial = true
            } else if (type.startsWith("multipart/")) part.array("parts").forEach { visit(it.jsonObject, depth + 1) }
            else partial = true // HTML is not rendered, attachments are never fetched.
        }
        visit(payload, 0)
        val body = parts.joinToString("\n\n"); if (body.length > 16384) partial = true
        return Selected(account, folder, message.string("id"), message.string("threadId"), header("message-id"),
            header("references"), header("from"), decodedHeader(header("subject")), body.take(16384), partial)
    }
    /** Sender selection is a separate visible native gesture, never inferred from message body. */
    fun replyRecipient(selected: Selected): String = mailboxes(selected.from).single()
}

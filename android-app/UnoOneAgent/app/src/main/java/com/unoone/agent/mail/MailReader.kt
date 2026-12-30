package com.unoone.agent.mail

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.Charset
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Reads the inbox over IMAP, and only reads. The mailbox is opened with EXAMINE, which the mail
 * service itself treats as read-only: nothing is marked read, moved or deleted, whatever else
 * goes wrong. Normal searches fetch headers only. Explicit latest-message requests can also
 * inspect BODYSTRUCTURE and peek one bounded inline text section, never attachment data.
 *
 * Small on purpose: about ten commands of a 40-year-old text protocol, written here rather than
 * pulled in as a mail library, so every byte that leaves the phone can be read in this one file.
 */
object MailReader {
    const val MAX_MESSAGES = 40
    private const val TIMEOUT_MS = 12_000

    sealed interface Result {
        /** [capped]: there was more recent mail than [MAX_MESSAGES]; only the newest were read. */
        data class Read(val items: List<MailItem>, val capped: Boolean, val detail: MailDetail? = null) : Result
        /** The service refused the address and password. [hint] is its own short reason, when it gave one. */
        data class Refused(val hint: String) : Result
        data object Unreachable : Result
        data object Unreadable : Result
        /** The service is there and the password was not judged: too many connections, maintenance, try later. */
        data object Busy : Result
        /** The server's certificate was not for its name. The password was not sent. */
        data object BadCertificate : Result
    }

    /** A reply larger or slower than any honest mail server gives for forty header lines. */
    internal class TooMuch(why: String) : Exception(why)
    private const val BYTE_BUDGET = 2_000_000L
    private const val DEADLINE_MS = 40_000L
    private const val MAX_LITERAL = 20_000
    // Android ICU rejects an unescaped closing brace even on a line with no literal.
    private val literalSize = Regex("""\{([0-9]{1,7})\}$""")

    /** How the connection is made; tests replace it with a plain local socket. */
    fun interface Connector { fun open(host: String, port: Int): Socket }

    val tls = Connector { host, port ->
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            val socket = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, port, true) as SSLSocket
            // The certificate must be for this very server name; without this line a certificate for any site would pass.
            socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            socket.soTimeout = TIMEOUT_MS
            socket.startHandshake()
            socket
        } catch (e: Exception) {
            try { plain.close() } catch (_: Exception) { }
            throw e
        }
    }

    /**
     * Recent mail in the inbox, newest first, [sinceDays] back from [today]. The mail service does
     * the narrowing ([unreadOnly], [fromWord]) so that the newest [MAX_MESSAGES] are the newest
     * that MATCH, not merely the newest. Blocking: call off the main thread.
     */
    fun read(host: String, port: Int, user: String, password: String, sinceDays: Int, today: LocalDate = LocalDate.now(),
             unreadOnly: Boolean = false, fromWord: String? = null, latest: MailAsk.Ask? = null, connector: Connector = tls): Result {
        return runSession(host, port, user, password, sinceDays, today, unreadOnly, fromWord, latest, connector, false)
    }

    /** Connection setup verifies the read-only INBOX without fetching a single sender or subject. */
    fun checkInbox(host: String, port: Int, user: String, password: String, connector: Connector = tls): Result =
        runSession(host, port, user, password, 0, LocalDate.now(), false, null, null, connector, true)

    private fun runSession(host: String, port: Int, user: String, password: String, sinceDays: Int, today: LocalDate,
                           unreadOnly: Boolean, fromWord: String?, latest: MailAsk.Ask?, connector: Connector,
                           checkOnly: Boolean): Result {
        val socket = try { connector.open(host, port) }
            catch (_: javax.net.ssl.SSLHandshakeException) { return Result.BadCertificate }
            catch (_: javax.net.ssl.SSLPeerUnverifiedException) { return Result.BadCertificate }
            catch (_: Exception) { return Result.Unreachable }
        try {
            socket.soTimeout = TIMEOUT_MS
            val session = Session(BufferedInputStream(socket.getInputStream()), socket.getOutputStream(), System.nanoTime() + DEADLINE_MS * 1_000_000)
            val hello = session.line() ?: return Result.Unreachable
            if (hello.startsWith("* BYE", ignoreCase = true)) return Result.Busy
            if (!hello.startsWith("* OK", ignoreCase = true)) return Result.Unreadable
            if (!sendable(user) || !sendable(password)) return Result.Refused("")
            val login = session.command("LOGIN ${quoted(user)} ${quoted(password)}")
            if (!login.ok) return when {
                login.status.isEmpty() -> Result.Unreachable
                busy(login.text) || login.status == "BAD" -> Result.Busy
                else -> Result.Refused(hint(login.text))
            }
            val examine = session.command("EXAMINE INBOX")
            if (!examine.ok) return Result.Unreadable
            fun finishWithoutHeaders(): Result.Read {
                try { session.command("LOGOUT") } catch (_: Exception) { }
                return Result.Read(emptyList(), false)
            }
            // UID * has no target in an empty mailbox; some providers reject that search.
            val exists = Regex("""\* +([0-9]+) +EXISTS *""", RegexOption.IGNORE_CASE)
            val counts = examine.untagged.mapNotNull { exists.matchEntire(it)?.groupValues?.get(1) }
            if (checkOnly) {
                // Require an actual mailbox size response, even if it is zero. Never infer access from LOGIN alone.
                if ((counts.lastOrNull()?.toLongOrNull() ?: -1L) !in 0L..4294967295L) return Result.Unreadable
                return finishWithoutHeaders()
            }
            if (counts.singleOrNull() == "0") return finishWithoutHeaders()
            val since = today.minusDays(sinceDays.toLong()).format(DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH))
            val narrowed = (if (unreadOnly) "UNSEEN " else "") + (fromWord?.takeIf { sendable(it) && it.length <= 60 }?.let { "FROM ${quoted(it)} " } ?: "")
            // UID * is the last assigned UID still present, independent of message dates.
            val criteria = if (latest != null && latest.from == null) "UID *" else "${narrowed}SINCE $since"
            val search = session.command("UID SEARCH $criteria")
            if (!search.ok) return Result.Unreadable
            val prefix = Regex("""^\* +SEARCH(?: +|$)""", RegexOption.IGNORE_CASE)
            val row = search.untagged.singleOrNull { prefix.containsMatchIn(it) } ?: return Result.Unreadable
            val ids = row.replaceFirst(prefix, "").trimEnd(' ')
                .replace(Regex(""" \(MODSEQ [0-9]{1,20}\)$""", RegexOption.IGNORE_CASE), "")
            if (ids.isEmpty()) return finishWithoutHeaders()
            val uids = ids.split(' ').filter { it.isNotEmpty() }.map {
                if (it.any { c -> c !in '0'..'9' }) return Result.Unreadable
                it.toLongOrNull()?.takeIf { id -> id in 1L..4294967295L } ?: return Result.Unreadable
            }.distinct().sorted()
            val newest = uids.takeLast(MAX_MESSAGES)
            val fetch = session.command("UID FETCH ${newest.joinToString(",")} (UID FLAGS INTERNALDATE BODY.PEEK[HEADER.FIELDS (FROM SUBJECT)])")
            if (!fetch.ok) return Result.Unreadable
            val items = fetch.untagged.mapNotNull { message(it) }.distinctBy { it.uid }.sortedByDescending { it.at }
            // Every message asked for must have come back readable. Fewer would be reported as "no mail", which it is not.
            if (items.map { it.uid }.toSet() != newest.toSet()) return Result.Unreadable
            val detail = latest?.let { MailDetail.lookup(session, it, items, uids.size > newest.size) }
            try { session.command("LOGOUT") } catch (_: Exception) { }
            return Result.Read(items, uids.size > newest.size, detail)
        } catch (_: TooMuch) {
            return Result.Unreadable
        } catch (_: javax.net.ssl.SSLException) {
            return Result.Unreachable
        } catch (_: java.io.IOException) {
            return Result.Unreachable
        } catch (_: Exception) {
            return Result.Unreadable
        } finally {
            try { socket.close() } catch (_: Exception) { }
        }
    }

    private fun busy(text: String): Boolean = Regex("\\[(?:UNAVAILABLE|LIMIT|INUSE|SERVERBUG|CONTACTADMIN)]|too many|try again|temporar|maintenance|rate limit", RegexOption.IGNORE_CASE).containsMatchIn(text)

    /** The service's reason in a few plain words; never the address or anything the owner typed. */
    private fun hint(text: String): String = when {
        text.contains("application-specific password", true) || text.contains("app password", true) -> "It asks for an app password."
        text.contains("AUTHENTICATIONFAILED", true) || text.contains("invalid credentials", true) -> "It says the address or password is wrong."
        Regex("imap[^.]{0,40}(?:disabled|not enabled|turned off)|(?:disabled|not enabled)[^.]{0,40}imap", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "It says IMAP is switched off for this account."
        text.contains("web login", true) || text.contains("browser", true) -> "It asks you to sign in on its website first."
        else -> ""
    }

    private fun quoted(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** Letters the quoted form cannot carry (a line break, non-ASCII): such a password is refused before anything is sent. */
    fun sendable(s: String): Boolean = s.isNotEmpty() && s.length <= 256 && s.all { it.code in 32..126 }

    internal class Reply(val status: String, val text: String, val untagged: List<String>) { val ok get() = status == "OK" }

    internal class Session(private val input: InputStream, private val output: OutputStream, private val deadlineNanos: Long = Long.MAX_VALUE) {
        private var count = 0
        private var budget = BYTE_BUDGET
        private fun spend(bytes: Int) {
            budget -= bytes
            if (budget < 0) throw TooMuch("reply too large")
            if (System.nanoTime() > deadlineNanos) throw TooMuch("reply too slow")
        }

        /** One line of the reply as text; a counted block ("{123}" at the end of a line) is read whole and joined on. */
        fun line(limit: Int = MAX_LITERAL): String? {
            val out = StringBuilder()
            while (true) {
                val raw = rawLine() ?: return if (out.isEmpty()) null else out.toString()
                out.append(raw)
                val block = literalSize.find(raw) ?: return out.toString()
                val size = block.groupValues[1].toInt()
                // A header block far larger than any real From and Subject is read past, not kept: the message is then shown without them.
                if (size > budget || (limit != MAX_LITERAL && size > limit)) throw TooMuch("literal too large")
                val keep = minOf(size, limit)
                val bytes = ByteArray(keep)
                var got = 0
                val chunk = ByteArray(4096)
                while (got < size) {
                    val n = if (got < keep) input.read(bytes, got, keep - got) else input.read(chunk, 0, minOf(chunk.size, size - got))
                    if (n < 0) throw java.io.IOException("cut short")
                    got += n; spend(n)
                }
                out.setLength(out.length - block.value.length)
                out.append('\u0001').append(if (size > limit) "" else String(bytes, Charsets.ISO_8859_1).let { rawText ->
                    if (limit != MAX_LITERAL) Base64.getEncoder().encodeToString(bytes) else rawText.replace('\u0001', ' ').replace('\u0002', ' ')
                }).append('\u0002')
            }
        }

        private fun rawLine(): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b >= 0) spend(1)
                if (b < 0) return if (bytes.size() == 0) null else throw java.io.IOException("incomplete line")
                if (b == '\n'.code) break
                if (b != '\r'.code && b != 1 && b != 2) bytes.write(b)
                if (bytes.size() > 100_000) throw TooMuch("line too long")
            }
            return bytes.toString("ISO-8859-1")
        }

        fun command(text: String, literalLimit: Int = MAX_LITERAL): Reply {
            val tag = "U${++count}"
            output.write("$tag $text\r\n".toByteArray(Charsets.ISO_8859_1))
            output.flush()
            val untagged = ArrayList<String>()
            while (true) {
                val line = line(literalLimit) ?: return Reply("", "", untagged)
                if (line.startsWith("$tag ")) {
                    val rest = line.substring(tag.length + 1).trimStart(' ')
                    return Reply(rest.substringBefore(' ').uppercase(Locale.ROOT), rest.substringAfter(' ', ""), untagged)
                }
                untagged.add(line)
                if (untagged.size > 2_000) throw TooMuch("too many lines")
            }
        }
    }

    private val internalDate = java.time.format.DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d-MMM-yyyy HH:mm:ss Z").toFormatter(Locale.ENGLISH)

    /** Text written by whoever sent the mail: no line breaks, hidden direction marks or control letters survive, and it is cut to [max]. */
    internal fun clean(text: String, max: Int): String =
        text.replace(Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+"), " ").replace(Regex("\\s+"), " ").trim().take(max)

    /** One "* n FETCH (…)" reply turned into a message, or null when it is not one. */
    internal fun message(line: String): MailItem? {
        if (!Regex("^\\* +\\d+ +FETCH +", RegexOption.IGNORE_CASE).containsMatchIn(line)) return null
        val uid = Regex("\\bUID +(\\d+)", RegexOption.IGNORE_CASE).find(line.substringBefore('\u0001'))?.groupValues?.get(1)?.toLongOrNull()
            ?: Regex("\\bUID +(\\d+)", RegexOption.IGNORE_CASE).find(line.substringAfterLast('\u0002'))?.groupValues?.get(1)?.toLongOrNull() ?: return null
        val outside = line.substringBefore('\u0001') + " " + line.substringAfterLast('\u0002', "")
        val flags = Regex("FLAGS +\\(([^)]*)\\)", RegexOption.IGNORE_CASE).find(outside)?.groupValues?.get(1).orEmpty()
        val date = Regex("INTERNALDATE +\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(outside)?.groupValues?.get(1)
        val at = date?.let { runCatching { ZonedDateTime.parse(it.trim(), internalDate).toInstant().toEpochMilli() }.getOrNull() } ?: return null
        val headers = if (line.contains('\u0001')) line.substringAfter('\u0001').substringBeforeLast('\u0002') else ""
        val fields = fields(headers)
        val (rawName, address) = sender(clean(decodeWords(fields["from"].orEmpty()), 400))
        // A display name that is itself an address ("rahul@example.com" <x@evil.example>) is dropped: the real address is shown instead.
        val name = clean(rawName, 40).takeUnless { it.contains('@') }.orEmpty()
        return MailItem(uid, name, clean(address, 120), clean(decodeWords(fields["subject"].orEmpty()), 200), at, unread = !flags.contains("\\Seen", ignoreCase = true))
    }

    /** Header lines, with continuation lines joined on. */
    internal fun fields(headers: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var key: String? = null
        for (raw in headers.split('\n')) {
            val line = raw.trimEnd('\r')
            if (line.isEmpty()) continue
            if ((line[0] == ' ' || line[0] == '\t') && key != null) { out[key] = (out[key] + " " + line.trim()).take(1_000); continue }
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            // Capped before any pattern is run over it: a header of a hundred thousand letters is a trap, not a name.
            out[key] = line.substring(colon + 1).trim().take(1_000)
        }
        return out
    }

    /** "Rahul Mehta <rahul@example.com>" → name and address. */
    internal fun sender(from: String): Pair<String, String> {
        val angle = Regex("^(.*)<([^<>\\s]+@[^<>\\s]+)>\\s*$").find(from.trim())
        if (angle != null) return angle.groupValues[1].trim().trim('"', '\'', ' ') to angle.groupValues[2].lowercase(Locale.ROOT)
        val bare = Regex("[^\\s<>\"]+@[^\\s<>\"]+").find(from)?.value.orEmpty()
        return "" to bare.lowercase(Locale.ROOT)
    }

    private val word = Regex("=\\?([^?\\s]+)\\?([bBqQ])\\?([^?\\s]*)\\?=")

    /** Names and subjects in other scripts arrive wrapped as =?utf-8?B?…?= ; this unwraps them. Raw 8-bit text is read as UTF-8. */
    internal fun decodeWords(text: String): String {
        val joined = text.replace(Regex("(\\?=)\\s+(=\\?)"), "$1$2")
        if (!word.containsMatchIn(joined)) {
            val bytes = joined.toByteArray(Charsets.ISO_8859_1)
            return if (bytes.any { it < 0 }) String(bytes, Charsets.UTF_8) else joined
        }
        return word.replace(joined) { m ->
            try {
                val charset = runCatching { Charset.forName(m.groupValues[1].substringBefore('*')) }.getOrDefault(Charsets.UTF_8)
                val bytes = if (m.groupValues[2].equals("B", true)) Base64.getMimeDecoder().decode(m.groupValues[3]) else quotedPrintable(m.groupValues[3])
                String(bytes, charset)
            } catch (_: Exception) { m.value }
        }
    }

    private fun quotedPrintable(s: String): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '=' && i + 3 <= s.length) {
                val hex = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) { out.write(hex); i += 3; continue }
            }
            out.write(if (c == '_') ' '.code else c.code)
            i++
        }
        return out.toByteArray()
    }
}

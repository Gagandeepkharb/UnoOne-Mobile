package com.unoone.agent.mail

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Mail desk, the pure part (2026-11-30): which server belongs to an address, which sentences
 * are about mail, how mail is ordered and said. No Android here, so it also serves the iPhone.
 *
 * The owner signs in with the address and a password inside UnoOne. The phone then talks straight
 * to the mail service (IMAP over TLS). Nothing passes through anyone else, and the inbox is only
 * ever opened read-only.
 */
object MailProviders {
    /** [note] is what the owner must know before trying; [works] false = this service no longer accepts a password from mail apps. */
    data class Server(val host: String, val port: Int, val name: String, val note: String, val works: Boolean = true)

    private const val APP_PASSWORD = "needs an app password, not your usual password"
    private val known: Map<String, Server> = buildMap {
        fun add(domains: String, server: Server) = domains.split('|').forEach { put(it, server) }
        add("gmail.com|googlemail.com", Server("imap.gmail.com", 993, "Gmail",
            "Gmail $APP_PASSWORD. Turn on 2-Step Verification in your Google Account, then open myaccount.google.com/apppasswords, create one for \"UnoOne\" and type its 16 letters here."))
        add("yahoo.com|yahoo.in|yahoo.co.in|ymail.com|rocketmail.com", Server("imap.mail.yahoo.com", 993, "Yahoo Mail",
            "Yahoo $APP_PASSWORD. In Yahoo: Account security → Generate app password."))
        add("icloud.com|me.com|mac.com", Server("imap.mail.me.com", 993, "iCloud Mail",
            "iCloud $APP_PASSWORD. At account.apple.com: Sign-In and Security → App-Specific Passwords."))
        add("zoho.com|zohomail.com", Server("imap.zoho.com", 993, "Zoho Mail",
            "Zoho allows this on paid plans only: turn on IMAP in Zoho Mail settings; with two-step sign-in it needs an app-specific password."))
        add("zoho.in|zohomail.in", Server("imap.zoho.in", 993, "Zoho Mail",
            "Zoho allows this on paid plans only: turn on IMAP in Zoho Mail settings; with two-step sign-in it needs an app-specific password."))
        add("rediffmail.com", Server("imap.rediffmail.com", 993, "Rediffmail", "Rediffmail allows this only on accounts where IMAP is enabled."))
        add("aol.com", Server("imap.aol.com", 993, "AOL Mail", "AOL $APP_PASSWORD."))
        add("gmx.com", Server("imap.gmx.com", 993, "GMX", "GMX: turn on IMAP in GMX settings first."))
        add("gmx.net", Server("imap.gmx.net", 993, "GMX", "GMX: turn on IMAP in GMX settings first."))
        add("fastmail.com|fastmail.fm", Server("imap.fastmail.com", 993, "Fastmail", "Fastmail $APP_PASSWORD."))
        add("outlook.com|hotmail.com|live.com|msn.com|outlook.in|live.in", Server("outlook.office365.com", 993, "Outlook / Hotmail",
            "Outlook and Hotmail stopped accepting a password from mail apps in September 2024; they allow only Microsoft's own sign-in screen, which UnoOne does not use. This address cannot be connected yet.",
            works = false))
    }

    fun domain(address: String): String? = address.trim().lowercase(Locale.ROOT).substringAfter('@', "").takeIf { it.contains('.') && !it.contains(' ') }

    fun isAddress(address: String): Boolean = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]{2,}$").matches(address.trim())

    /** The server for an address, or null when it is not one UnoOne knows: then the owner types the server (a work or college address). */
    fun forAddress(address: String): Server? = domain(address)?.let { known[it] }

    /** Google may show an app password in four groups. Keep other IMAP secrets unchanged. */
    internal fun signInSecret(address: String, input: String): String {
        val value = input.trim()
        if (forAddress(address)?.host != "imap.gmail.com") return value
        val grouped = Regex("[A-Za-z]{4}(?:[ \u00a0\u202f][A-Za-z]{4}){3}")
        return if (grouped.matches(value)) value.filter { it.isLetter() } else value
    }

    /** A server the owner typed: "mail.example.com" or "mail.example.com:993". Only a plain host name and a port are accepted. */
    fun custom(text: String): Server? {
        val m = Regex("^([a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?)(?::(\\d{2,5}))?$").matchEntire(text.trim().lowercase(Locale.ROOT)) ?: return null
        val port = m.groupValues[2].toIntOrNull() ?: 993
        if (!m.groupValues[1].contains('.') || port !in 1..65535) return null
        return Server(m.groupValues[1], port, m.groupValues[1], "")
    }
}

/** Header-only search result. Body excerpts are kept separate. */
data class MailItem(val uid: Long, val fromName: String, val fromAddress: String, val subject: String, val at: Long, val unread: Boolean) {
    val sender: String get() = fromName.ifBlank { fromAddress.substringBefore('@').ifBlank { "unknown sender" } }
}

object MailAsk {
    /** [from] = only mail from this sender; [unreadOnly] false = everything recent, read or not. */
    enum class Detail { READ, SUMMARY, ATTACHMENTS }
    data class Ask(val from: String?, val unreadOnly: Boolean, val days: Int, val priority: Boolean = false, val detail: Detail? = null)

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private const val MAIL = "(?:e-?mails?|mails?|inbox|gmail|messages\\s+in\\s+my\\s+inbox)"
    private val lead = rx("^(?:(?:please|kindly|just|hey|ok|okay|can\\s+you|could\\s+you|will\\s+you)\\s+)+")
    private val trail = rx("(?:[,\\s]+(?:please|once|for\\s+me|now|na|zara))+$")
    private const val KIND = "(?:new\\s+|unread\\s+|latest\\s+|recent\\s+|today'?s\\s+)?"
    /** A request to look: a verb, then the mail. */
    private val check = rx("^(?:(?:check(?:\\s+for)?|read(?:\\s+out)?|show(?:\\s+me)?|go\\s+through)\\s+(?:my\\s+|the\\s+)?$KIND$MAIL|what(?:'?s|\\s+is)\\s+(?:new\\s+)?in\\s+my\\s+$MAIL)$")
    /** A question: "do I have any new mail", "any unread emails", "got any mail". A bare "mail today" or "some mail" is not one. */
    private val any = rx("^(?:(?:do\\s+i\\s+have|have\\s+i\\s+got|is\\s+there|are\\s+there|did\\s+i\\s+get|did\\s+i\\s+receive|got)\\s+(?:any\\s+|some\\s+)?(?:new\\s+|unread\\s+)?$MAIL|" +
        "any\\s+(?:new\\s+|unread\\s+)?$MAIL|(?:my\\s+)?(?:new|unread|latest|today'?s)\\s+$MAIL)(?:\\s+today)?$")
    private val hinglish = rx("^(?:(?:mera\\s+|meri\\s+)?(?:e-?mail|mail)\\s+(?:check|dekho|padho|batao)(?:\\s+(?:karo|kar\\s+do))?|(?:koi\\s+)?(?:naya\\s+|nayi\\s+)?(?:e-?mail|mail)\\s+(?:aaya|aayi|aya|hai)(?:\\s+hai)?(?:\\s+kya)?)$")
    /** "any mail from Rahul": a question or a request, the word mail, then one sender. */
    private val from = rx("^(?:do\\s+i\\s+have\\s+|is\\s+there\\s+|did\\s+i\\s+get\\s+|did\\s+i\\s+receive\\s+|check(?:\\s+for)?\\s+|show(?:\\s+me)?\\s+|read(?:\\s+me|\\s+out)?\\s+)?(?:(?:any|a|an|the|my)\\s+)?(?:new\\s+|unread\\s+|latest\\s+)?(?:e-?mails?|mails?)\\s+from\\s+" +
        "([\\p{L}][\\p{L} .&'-]{0,40})$")
    private val fromLead = rx("^(?:do\\s+i\\s+have|is\\s+there|did\\s+i|check|show|read|any)\\b")
    /** After "from", these are a time, a place or a second question, not a sender. */
    private val notASender = rx("\\b(?:today|yesterday|tomorrow|tonight|last|past|this|next|week|month|year|days?|monday|tuesday|wednesday|thursday|friday|saturday|sunday|morning|evening|" +
        "or|and|yet|arrived|came|come|here|now|anyone|anybody|someone|somebody|me|you|it|phone)\\b")
    private val article = rx("^(?:the|my|our|a|an)\\s+")
    /** Sentences that only mention mail: writing, sending, setting up, counting. Other lanes or the brain own them. */
    private val notMine = rx("\\b(?:open|launch|send|write|draft|compose|reply|forward|delete|archive|move|mark|unsubscribe|search\\s+the\\s+web|address|id|password|account|app|settings?|set\\s+up|setup|connect|sign|log\\s*in|how|why|what\\s+is\\s+(?:an?\\s+)?e-?mail)\\b")

    private val summary = rx("^(?:please )?(?:give me (?:a )?summary of|summarise|summarize|show me) (?:my )?important (?:mail|emails?)$")
    private val latest = rx("^(read(?: out| me)?|summari[sz]e|give me (?:a )?summary of|(?:list|show)(?: me)? (?:the )?attachments (?:on|in|from)) (?:my |the )?(?:latest|last|newest) (?:e-?mail|mail)(?: from (.+))?$")
    private val person = rx("[\\p{L}][\\p{L}\\p{M} .&'-]{0,40}")
    private val mailbox = rx("[a-z0-9_.+'-]+@[a-z0-9.-]+\\.[a-z]{2,}")
    fun parse(input: String): Ask? {
        val text = input.trim().trimEnd('.', '?', '!').replace(Regex("\\s+"), " ").replaceFirst(lead, "").replace(trail, "")
        if (text.length !in 4..80) return null
        latest.matchEntire(text)?.let { m ->
            val who = m.groupValues[2].trim().replaceFirst(article, "").ifEmpty { null }
            if (who != null && !mailbox.matches(who) &&
                (who.length < 2 || !person.matches(who) || notASender.containsMatchIn(who))) return null
            val mode = when (m.groupValues[1].lowercase(Locale.ROOT).substringBefore(' ')) {
                "read" -> Detail.READ
                "show", "list" -> Detail.ATTACHMENTS
                else -> Detail.SUMMARY
            }
            return Ask(who, false, 30, detail = mode)
        }
        if (summary.matches(text)) return Ask(null, true, 3, true)
        from.matchEntire(text)?.let { m ->
            val who = m.groupValues[1].trim().replaceFirst(article, "")
            // Words before "from" decide whether this is ours ("send a mail from…" is not); the sender's own name never does ("Mark", "App Store").
            if (notMine.containsMatchIn(text.substringBefore(" from ")) || !fromLead.containsMatchIn(text)) return null
            if (who.length < 2 || notASender.containsMatchIn(who)) return null
            return Ask(who, unreadOnly = false, days = 14)
        }
        if (notMine.containsMatchIn(text)) return null
        // A bare "mail" or "inbox" is a word, not a question.
        if (rx("^$MAIL$").matches(text)) return null
        if (check.matches(text) || any.matches(text) || hinglish.matches(text)) {
            // "check my mail" means what has not been read; "show my latest mail" means the newest, read or not.
            val all = rx("\\b(?:latest|recent|today'?s)\\b").containsMatchIn(text)
            return Ask(null, unreadOnly = !all, days = if (all) 2 else 3)
        }
        return null
    }

    /** The one word of a sender the mail service is asked to look for: the longest plain word of three letters or more. */
    fun serverWord(who: String): String? = who.split(Regex("[^A-Za-z0-9]+")).filter { it.length >= 3 }.maxByOrNull { it.length }

    // ── Ordering and wording ────────────────────────────────────────────────────────────
    private val machine = rx("no-?reply|do-?not-?reply|donotreply|notifications?@|alerts?@|newsletter|mailer|marketing|promo|offers?@|updates?@|news@|info@|digest|bounce")
    private val matters = rx("\\b(?:urgent|important|action\\s+required|due|overdue|invoice|payment|interview|offer\\s+letter|deadline|reminder|expir|verify|security\\s+alert|otp|refund|appointment|ticket|booking)\\b")

    /** People before machines, things that ask for action before the rest, newest first. */
    fun ranked(items: List<MailItem>): List<MailItem> = items.sortedWith(
        compareByDescending<MailItem> { (if (!machine.containsMatchIn(it.fromAddress)) 2 else 0) + (if (matters.containsMatchIn(it.subject)) 1 else 0) }
            .thenByDescending { it.at })

    /**
     * Is this mail from the sender the owner named? Each word of three letters or more must appear
     * in the sender's name or address ("hdfc" finds "HDFCBank InstaAlerts", "rahul" finds
     * rahulmehta92@…). Shorter words must be a whole word of the name.
     */
    fun matchesSender(item: MailItem, who: String): Boolean {
        val want = who.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in setOf("the", "my", "our", "a", "an") }
        val hay = (item.fromName + " " + item.fromAddress).lowercase(Locale.ROOT)
        val words = hay.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
        return want.isNotEmpty() && want.all { if (it.length >= 3) hay.contains(it) else it in words }
    }

    /** A one-time code in a subject line is never read out or shown: anyone near the phone could use it. */
    fun safeSubject(subject: String): String {
        val clean = subject.replace(Regex("\\s+"), " ").trim().ifBlank { "(no subject)" }
        val aboutACode = rx("\\b(?:otp|one[- ]time|verif\\w*|passcode|password|pin|code|sign[- ]?in|log[- ]?in|2fa|token|authenticat\\w*|access\\s+key)\\b|ओटीपी|कोड").containsMatchIn(clean)
        if (!aboutACode) return clean
        // Digits in any script, with or without spaces or dashes between them, and a short letter-and-digit code after "code is".
        return clean.replace(Regex("(?<![\\p{L}\\p{N}])\\p{Nd}(?:[ -]?\\p{Nd}){3,9}(?![\\p{N}])|(?<=\\p{L})\\p{Nd}{4,10}"), "(code hidden)")
            .replace(rx("\\b((?:code|otp|token|password|passcode)\\s+(?:is|:)\\s*)(?=[A-Z0-9]*\\d)[A-Z0-9]{4,10}\\b"), "$1(code hidden)")
    }

    private val dayFmt = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private fun whenSaid(at: Long, today: LocalDate, zone: ZoneId): String {
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        return when (day) { today -> "today"; today.minusDays(1) -> "yesterday"; else -> day.format(dayFmt) }
    }

    const val SHOWN = 5
    /** Per inbox, when several addresses are connected. */
    const val SHOWN_EACH = 3

    /** [items] = what matched, already ranked. [capped] = more matched than UnoOne reads at once; then every count is of the newest ones only. */
    fun say(ask: Ask, items: List<MailItem>, address: String, capped: Boolean, today: LocalDate, zone: ZoneId,
            shown: Int = SHOWN, named: Boolean = false): String {
        val span = "the last ${ask.days} days"
        // With several addresses connected, each answer opens with whose inbox it is.
        val whose = if (named) "$address: " else ""
        if (capped && ask.from != null) {
            val detail = if (items.isEmpty()) "No matching sender in that sample. Older matches are unknown."
                else say(ask, items, address, false, today, zone, shown, false)
            return "$address: Checked only the newest ${MailReader.MAX_MESSAGES} search results. $detail"
        }
        if (items.isEmpty()) return when {
            ask.from != null -> "I found no sender matching \"${ask.from}\" in $span in the inbox of $address."
            ask.unreadOnly -> "No unread mail from $span in the inbox of $address."
            else -> "No mail in $span in the inbox of $address."
        }
        val what = when {
            ask.from != null -> "from \"${ask.from}\" in $span"
            ask.unreadOnly -> "unread, from $span"
            else -> "from $span"
        }
        val head = whose + (if (capped) "More than ${MailReader.MAX_MESSAGES} messages $what; these are from the newest ${MailReader.MAX_MESSAGES}:"
            else "${items.size} ${if (items.size == 1) "message" else "messages"} $what:")
        val lines = items.take(shown).map {
            // The address is shown beside the name when a sender was asked for, so a look-alike name cannot pass as someone else.
            val who = if (ask.from != null && it.fromName.isNotBlank()) "${it.sender} <${it.fromAddress}>" else it.sender
            "$who — \"${safeSubject(it.subject).take(90)}\" (${whenSaid(it.at, today, zone)}${if (!ask.unreadOnly && it.unread) ", unread" else ""})"
        }
        val more = if (items.size > shown) "\n…and ${items.size - shown} more." else ""
        return (if (ask.priority) "Unread highlights based on senders and subjects only. I did not read message bodies.\n" else "") +
            head + "\n" + lines.joinToString("\n") + more
    }

    fun spoken(text: String): String = text.replace(" — ", ": ").replace("\n", ". ").replace("..", ".")

    const val NO_ACCOUNT = "No mail account is connected. Open the side panel, tap \"Mail accounts\", and enter your address and app password."
    const val OFFLINE_ONLY = "Offline only is on, so I did not check your mail — nothing left this phone. Say \"allow web lookups\" to let me."
    const val NO_NET = "I could not reach your mail service. Check the internet connection and ask again."
    const val REFUSED = "Your mail service refused the sign-in. If the password was changed or the app password was removed, open \"Mail accounts\" in the side panel and enter it again."
    const val LOCKED = "I could not unlock the saved mail password on this phone. Open \"Mail account\" in the side panel and enter it again."
    const val BUSY = "Your mail service would not let me in just now (it is busy, or allows only so many connections). Your password is not the problem. Ask again in a few minutes."
    const val BAD_CERTIFICATE = "The mail server's security certificate did not match its name, so I did not send your password and read nothing."
    const val UNREADABLE = "Your mail service answered in a way I could not read, so I do not know what is in the inbox. Please ask again."
}

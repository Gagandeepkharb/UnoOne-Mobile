package com.unoone.agent.life

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * What UnoOne can know about the owner's day from signals already on the phone. Everything
 * here is deterministic (no model) and carries its SOURCE, so every line of a brief can be
 * checked. Nothing is inferred beyond what the text says.
 *
 * Bills favour PRECISION over recall (two independent reviews, 2026-11-16): it is better to
 * miss a bill than to tell the owner an advertisement is "overdue". A bill needs a bill word,
 * a statement that it is owed, and an amount that the wording ties to the bill ("bill of
 * Rs …", "total due Rs …") — never an amount tied to "earn", "from", "min due" or "late fee".
 * Offers, questions, order totals and one-time-code texts are not bills.
 */
object LifeFacts {
    /** One captured notification (already redacted at capture). */
    data class Signal(val app: String, val title: String, val text: String, val at: Long)

    data class Source(val label: String, val at: Long)

    data class Bill(val name: String, val amount: String, val due: LocalDate?, val source: Source)

    data class Ask(val from: String, val text: String, val source: Source)

    private val WHATSAPP = setOf("com.whatsapp", "com.whatsapp.w4b")
    private const val GMAIL = "com.google.android.gm"
    /** Chat apps whose notifications are one person (or a group) talking. */
    private val CHAT_APPS = WHATSAPP + setOf("org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca", "com.instagram.android")
    /** SMS apps: a PERSON's text counts as chat; a business header ("AD-BESCOM", "57575") does not. */
    private val SMS_APPS = setOf("com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging", "com.android.messaging")
    private val businessSender = Regex("^[A-Za-z]{2}-[A-Za-z0-9]{3,}(?:-[A-Za-z])?$|^[A-Z0-9]{3,9}$|^\\+?\\d{3,7}$")
    /** A message from a person in a chat or SMS app (not a business SMS header, not mail). */
    internal fun isPersonal(s: Signal): Boolean = s.app in CHAT_APPS || (s.app in SMS_APPS && !businessSender.matches(s.title.trim()))
    /** "WhatsApp" / "Telegram" / "Messages" / "Gmail" for a captured message's app. */
    fun via(app: String): String = when (app) {
        in WHATSAPP -> "WhatsApp"; GMAIL -> "Gmail"; "org.telegram.messenger" -> "Telegram"; "org.thoughtcrime.securesms" -> "Signal"
        "com.facebook.orca" -> "Messenger"; "com.instagram.android" -> "Instagram"; in SMS_APPS -> "Messages"; else -> "a message"
    }
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private val billWord = rx("\\b(bill|bills|invoice|emi|premium|rent|fees?|dues|" +
        "(?:amount|total|minimum|min\\.?)\\s+(?:amount\\s+)?due|payment\\s+(?:is\\s+)?due|due\\s+amount|outstanding)\\b|" +
        "(?:₹|\\brs\\.?|\\binr)\\s*[0-9][0-9,.]*\\s+(?:is\\s+)?(?:due|overdue)\\b|बिल|किस्त|किराया")
    /** The message must SAY it is owed. */
    private val owedWord = rx("\\b(due|overdue|pay\\s+by|payable|will\\s+be\\s+(?:auto[- ]?)?debited|last\\s+date|outstanding\\s+(?:is|of|amount|balance)|pending)\\b|बकाया|तक\\s+भर")
    /** Advertising, order updates and one-time-code texts — never a bill. A question mark is one too: bills do not ask. */
    private val notABill = rx("\\?|\\b(offer|offers|deals?|earn|rewards?|win|pre[- ]?approved|apply\\s+(?:now|before|today)|limit\\s+up\\s*to|shop\\s+now|" +
        "no[- ]cost\\s+emi|recharge\\s+with|sale|discount|voucher|coupon|admissions?|as\\s+low\\s+as|could\\s+be|" +
        "otp|one[- ]time|use\\s+code|promo\\s+code|authori[sz]e|your\\s+order|order\\s+(?:delivered|placed|confirmed|picked|is)|delivered|" +
        // already settled, not owed, owed TO the owner, or a card-spend alert
        "(?:fully|already)\\s+paid|(?:is|was|been)\\s+paid|paid\\s+by|waived|nothing\\s+due|not\\s+due|no\\s+payment\\s+pending|payable\\s+to\\s+you|will\\s+be\\s+paid|" +
        "refund|raised\\s+to|spent|purchase|withdrawn|credited|txn|" +
        // more advertising
        "or\\s+more|gifts?|available\\s+on|payment\\s+received|received\\s+(?:your\\s+)?payment|payment\\s+successful|successfully|starting|per\\s+year|(?:limited|few)\\s+seats|reminders\\s+are\\s+now)\\b|(?<!toll[ -])\\bfree\\b")
    /** A payment that did NOT happen: such a message is neither a receipt nor a reason to close a bill. */
    private val notPaid = rx("\\b(?:not|unsuccessful|failed|declined|couldn'?t|if\\s+(?:the\\s+)?amount|if\\s+debited|insufficient)\\b|n't\\b")
    private val futureDebit = rx("(?:will|shall|to)\\s+be\\s+(?:auto[- ]?)?debited")
    /** The message itself says money is still owed — then it is a bill even if it also mentions a payment. */
    private val stillOwed = rx("\\b(?:is|are)\\s+due\\b|\\bdue\\s+(?:on|by|date)\\b|\\boverdue\\b|\\boutstanding\\b")
    private val CHAT_BILL_KINDS = setOf("Rent", "Maintenance bill", "School fees")
    private val ignoreIf = rx("(?:please\\s+|kindly\\s+)?ignore\\s+if[^.]*\\.?")
    /** Money already paid. ("ignore if already paid" and "will be debited" are removed before this is tried.) */
    private val receipt = rx("\\b(payment\\s+(?:of\\s+\\S+(?:\\s+\\S+){0,5}\\s+)?(?:is\\s+)?(?:received|successful|completed)|payment\\s+successful|successfully\\s+paid|" +
        "has\\s+been\\s+paid|thank\\s+you\\s+for\\s+(?:your\\s+|the\\s+)?payment|thanks\\s+for\\s+paying|received\\s+(?:your\\s+)?payment|" +
        "paid\\s+successfully|you\\s+paid|paid\\s+to|debited|(?:fully|already)\\s+paid|recharge\\s+(?:of\\s+\\S+\\s+\\S+\\s+)?successful)\\b|भुगतान\\s+प्राप्त")
    private val amount = rx("(?:₹|\\brs\\.?|\\binr)\\s*([0-9][0-9,]*[0-9](?:\\.[0-9]{1,2})?|[0-9](?:\\.[0-9]{1,2})?)")
    // What the words just before an amount say it is.
    private val lesserBefore = rx("\\b(?:min(?:imum)?\\.?|late|avl\\.?|available|bal(?:ance)?|cashback|earn|rewards?|save|up\\s*to|from|as\\s+low\\s+as|worth|at|limit|loan\\s+of|" +
        "loan\\s+(?:amount|outstanding)|principal|previous|last\\s+month|after\\s+(?:the\\s+)?due\\s+date|share|only|just)\\b[^.]{0,30}$")
    private val totalBefore = rx("\\b(?:total|outstanding|net\\s+payable|amount\\s+payable)\\b[^.]{0,30}$")
    // What the words just AFTER an amount say it is ("Rs 23,456 total, Rs 1,172 minimum", "Rs 599 is due on your Airtel number").
    private val lesserAfter = rx("^\\s*(?:/-)?\\s*\\(?\\s*(?:min\\b|minimum)")
    private val totalAfter = rx("^\\s*(?:/-)?\\s*\\(?\\s*total\\b")
    private val owedAfter = rx("^\\s*(?:/-)?\\s*(?:only\\s+)?(?:is\\s+|are\\s+)?(?:due|overdue|pending|outstanding)\\b")
    private val owedBefore = rx("\\b(?:bill|emi|rent|premium|fees?|invoice|dues?|payment|amount|instal?lment|बिल|किस्त|किराया)\\b[^.]{0,30}$")

    /** Whole-word kinds, most specific first. */
    private val kinds: List<Pair<Regex, String>> = listOf(
        "electricity|power\\s+bill|bijli" to "Electricity bill", "credit\\s+card|card\\s+(?:bill|statement|dues)" to "Credit card bill",
        "water\\s+bill|water\\s+charges" to "Water bill", "gas\\s+bill|lpg|piped\\s+gas" to "Gas bill",
        "broadband|wi-?fi|fibre|fiber|fibernet|internet\\s+bill" to "Broadband bill", "postpaid|mobile\\s+bill" to "Mobile bill",
        "insurance|premium|policy" to "Insurance premium", "emi|loan" to "Loan EMI", "rent" to "Rent",
        "recharge" to "Recharge", "school\\s+fees?|tuition" to "School fees", "maintenance|society" to "Maintenance bill", "subscription|renewal" to "Subscription",
        "(?:income|property|road)\\s+tax|tax\\s+(?:payment|due)" to "Tax payment", "invoice" to "Invoice",
    ).map { rx("\\b(?:${it.first})\\b") to it.second }

    private fun day(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

    private fun appLabel(app: String): String = when {
        app in WHATSAPP -> "WhatsApp"
        app == "com.google.android.gm" -> "Gmail"
        app == "com.google.android.calendar" -> "Calendar"
        app.contains("messaging") || app.contains("mms") || app.contains("sms") -> "Messages"
        else -> app.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

    /** "AD-BESCOM" / "VM-BESCOM" / "BESCOM" → "bescom": the same biller under different SMS headers. */
    internal fun sender(title: String): String = title.trim().lowercase().replace(Regex("^[a-z]{2}-"), "").replace(Regex("-[a-z]$"), "").replace(Regex("[^a-z0-9]+"), "")

    private fun number(raw: String): String = raw.replace(",", "").let { if (it.contains('.')) it.trimEnd('0').trimEnd('.') else it }

    private fun kind(text: String): String? = kinds.firstOrNull { it.first.containsMatchIn(text) }?.second

    /** The kind of bill a text is about ("Electricity bill"), or null. */
    fun kindOf(text: String): String? = kind(text)

    /** The kind of bill a message says was PAID, or null when it is not a receipt or names no kind. */
    fun paidKind(signal: Signal): String? {
        if (isPersonal(signal)) return null
        val all = ignoreIf.replace("${signal.title} ${signal.text}", " ")
        // A reminder to pay, a failed payment, a debit still to come, or an advertisement is not a receipt.
        if (notPaid.containsMatchIn(all) || futureDebit.containsMatchIn(all) || stillOwed.containsMatchIn(all) || notAReceipt.containsMatchIn(all)) return null
        if (!clearReceipt.containsMatchIn(all) || amount.find(all) == null) return null
        return kind(all)
    }
    /** Stricter than [receipt]: a bare "debited" or "paid to" says money moved, not which bill was settled. */
    private val clearReceipt = rx("\\bpayment\\s+(?:of\\s+\\S+(?:\\s+\\S+){0,5}\\s+)?(?:is\\s+)?(?:received|successful|completed)\\b|\\bsuccessfully\\s+paid\\b|\\bhas\\s+been\\s+paid\\b|" +
        "\\bthank\\s+you\\s+for\\s+(?:your\\s+|the\\s+)?payment\\b|\\breceived\\s+(?:your\\s+)?payment\\b|\\bpaid\\s+successfully\\b|\\brecharge\\s+(?:of\\s+\\S+\\s+\\S+\\s+)?successful\\b|भुगतान\\s+प्राप्त")
    private val notAReceipt = rx("\\b(?:offer|pre-?approved|apply\\s+now|cashback|eligible|upgrade|congratulations|instant\\s+(?:personal\\s+)?loan|get\\s+(?:a\\s+)?loan|win)\\b")

    private fun billName(signal: Signal): String {
        val kind = kind("${signal.title} ${signal.text}")
        val who = signal.title.trim().take(40)
        return when {
            kind != null && who.isNotBlank() -> "$kind ($who)"
            kind != null -> kind
            who.isNotBlank() -> who
            else -> "A bill"
        }
    }

    /**
     * The amount that IS the bill, judged by the words just before each amount (back to the
     * previous amount): "total due Rs …" wins; otherwise the first "bill/EMI/rent/… Rs …".
     * Amounts introduced by "min due", "late fee", "earn", "from", "up to", "avl bal" are
     * never the bill. Null when no amount is tied to the bill — then it is not shown as one.
     */
    internal fun billAmount(all: String): String? {
        var from = 0
        var owed: String? = null
        for (m in amount.findAll(all)) {
            val before = all.substring(from, m.range.first)
            from = m.range.last + 1
            val after = all.substring(from).take(40)
            if (lesserAfter.containsMatchIn(after)) continue
            if (totalAfter.containsMatchIn(after)) return m.groupValues[1]
            if (lesserBefore.containsMatchIn(before)) continue
            if (totalBefore.containsMatchIn(before)) return m.groupValues[1]
            if (owed == null && (owedBefore.containsMatchIn(before) || owedAfter.containsMatchIn(after))) owed = m.groupValues[1]
        }
        return owed
    }

    /**
     * Bills that still look open, oldest-due first. A later RECEIPT closes a bill when it is
     * about the same biller (its sender, or the biller named as a whole word in its text) AND
     * names the same amount — or, with no amount, when that biller has exactly one open bill or
     * the receipt names the same kind of bill. Bills overdue by more than [staleDays] are
     * dropped as unknowable rather than shown as "overdue". From a chat app a bill also needs
     * a due date, so friends talking about a dinner bill are not bills.
     */
    fun bills(signals: List<Signal>, zone: ZoneId, today: LocalDate? = null, staleDays: Long = 21): List<Bill> {
        data class Open(val signal: Signal, val bill: Bill, val amount: String, val kind: String?)
        val open = LinkedHashMap<String, Open>()
        for (s in signals.sortedBy { it.at }) {
            val all = ignoreIf.replace("${s.title} ${s.text}".take(LifeDates.MAX_TEXT), " ")
            val isReceipt = receipt.containsMatchIn(futureDebit.replace(all, " ")) && !notPaid.containsMatchIn(all)
            if (isReceipt) {
                val paid = amount.find(all)?.groupValues?.get(1)?.let(::number)
                val tokens = all.lowercase().split(Regex("[^a-z0-9]+")).toSet()
                val paidKind = kind(all)
                // A chat message closes only a bill from that same person; a biller named inside someone's chat is not a receipt.
                fun sameBiller(o: Open) = sender(o.signal.title).let { it.length >= 3 && (it == sender(s.title) || (s.app !in CHAT_APPS && it in tokens)) }
                // A receipt that names a different kind of bill ("insurance premium" vs a card bill, a recharge vs postpaid) closes nothing.
                val candidates = open.entries.filter { sameBiller(it.value) && (paidKind == null || it.value.kind == null || it.value.kind == paidKind) }
                val closed = when {
                    paid != null -> candidates.filter { it.value.amount == paid }
                    sender(s.title).length >= 3 && candidates.size == 1 -> candidates
                    else -> emptyList()
                }
                closed.forEach { open.remove(it.key) }
                if (closed.isNotEmpty() && !rx("\\boutstanding\\b").containsMatchIn(all)) continue
                // "Thank you for Rs 2,000. Your outstanding is Rs 10,000 due on 25 Nov" is ALSO a bill: go on only when it says money is still owed.
                if (!stillOwed.containsMatchIn(all)) continue
            }
            if (!billWord.containsMatchIn(all) || !owedWord.containsMatchIn(all) || notABill.containsMatchIn(all)) continue
            val raw = billAmount(all) ?: continue
            val value = number(raw)
            if (value.toDoubleOrNull()?.let { it <= 0.0 } != false) continue
            val due = LifeDates.dueDate(all, day(s.at, zone))?.date
            // From a chat: only what a landlord, society or school sends — with a due date, to one person, not about themselves.
            if (s.app in CHAT_APPS && (due == null || kind(all) !in CHAT_BILL_KINDS || groupTitle.containsMatchIn(s.title) || rx("\\bmy\\b").containsMatchIn(s.text))) continue
            val bill = Bill(billName(s), "₹$raw", due, Source(appLabel(s.app), s.at))
            val key = "${sender(s.title)}|$value"
            open.remove(key); open[key] = Open(s, bill, value, kind(all))
        }
        return open.values.map { it.bill }
            .filter { b -> today == null || b.due == null || !b.due.isBefore(today.minusDays(staleDays)) }
            .sortedWith(compareBy<Bill>({ it.due == null }, { it.due }, { -it.source.at }))
    }

    private val lineBreaks = Regex("[\\s\\p{Cntrl}\\u0085\\u2028\\u2029]+")
    /** Invisible marks that can hide or reorder text. The joiners U+200C/U+200D are kept: Indic scripts and emoji need them. */
    private val invisible = Regex("[\\u00AD\\u061C\\u180E\\u200B\\u200E\\u200F\\u202A-\\u202E\\u2060\\u2066-\\u2069\\uFEFF]")
    private val spaces = object { fun replace(s: String, with: String): String = lineBreaks.replace(invisible.replace(s, ""), with) }
    /** A message text as one clean line. */
    fun tidyText(text: String): String = spaces.replace(text.take(1_000), " ").trim()
    /** A sender title as one clean line (count suffix and invisible characters removed). */
    fun tidyTitle(title: String): String = countSuffix.replace(spaces.replace(title.take(80), " "), "").trim().take(40)
    /** One line each, bounded: a sender or a message can never forge a second line or a bullet in a reply. */
    private fun clean(s: Signal): Signal = s.copy(title = countSuffix.replace(spaces.replace(s.title.take(80), " "), "").trim().take(40),
        text = spaces.replace(s.text.take(1_000), " ").trim())
    private val appNames = setOf("whatsapp", "telegram", "signal", "messenger", "instagram", "messages", "gmail")

    /** One-to-one chat and personal SMS messages only: no groups, broadcasts, reactions or the owner's own lines. */
    fun personalMessages(signals: List<Signal>, includeMail: Boolean = false): List<Signal> =
        signals.asSequence().filter { isPersonal(it) || (includeMail && it.app == GMAIL) }
            .map { clean(it) }
            .filter { it.title.isNotBlank() && !it.title.equals("you", true) && it.title.lowercase() !in appNames && !groupTitle.containsMatchIn(it.title) &&
                !senderPrefix.containsMatchIn(it.text) && !broadcast.containsMatchIn(it.text) }
            .toList()

    /** One message that is a person's question or request (for a message card). */
    fun looksLikeAsk(s: Signal): Boolean = s.app in CHAT_APPS && personalMessages(listOf(s)).any { m ->
        val text = anyLink.replace(m.text.take(500), " ")
        text.count(Char::isLetter) >= 4 && askShape.containsMatchIn(text) && !notAPersonAsking.containsMatchIn(m.text)
    }
    private val anyLink = Regex("\\S+\\.\\S+[/?]\\S*")
    /** Businesses, forwards, reactions and code texts that happen to contain a question. */
    private val notAPersonAsking = rx("\\b(?:rate\\s+us|recharge|cart|txn|transaction|join|forward\\s+to|is\\s+(?:this|it)\\s+you|your\\s+code|is\\s+your\\s+code|biryani\\s+is\\s+waiting|hungry|" +
        "want\\s+\\d|need\\s+more|did\\s+you\\s+forget\\s+something|how\\s+was\\s+your|lol|haha|maybe)\\b|^\\P{L}*(?:to|liked|loved|laughed\\s+at|emphasi[sz]ed|reacted)\\s+[\"“]|^\\s*\\P{L}{1,3}\\s+to\\s+[\"“]")

    data class Promised(val from: String, val text: String, val source: Source)

    /**
     * The SENDER saying THEY will do something FOR THE OWNER: "I'll send it", "I'll call you", "I'll let you know",
     * "bhej dunga". Not "he will call you", not "you will send me", not "I'll call Rahul", not "I'll bring my laptop".
     */
    private val willDo = rx("^(?:ok(?:ay)?[, ]+|sure[, ]+|yes[, ]+|haan[, ]+)?(?:i'?ll|i\\s+will|i\\s+shall)\\s+(?:(?:send|share|forward)\\s+(?:you|u|it|them|this)\\b|(?:send|share|forward)\\s+the\\s+\\w+(?:\\s+\\w+)?(?:\\s+(?:to\\s+you|today|tomorrow|tonight|soon|by\\s+\\w+|in\\s+the\\s+\\w+))?\\s*[.!]*$|(?:mail|email)\\s+(?:you|u)\\b|" +
        "(?:call|pay|tell|update|inform|remind|text|message|ping)\\s+(?:you|u)\\b|let\\s+(?:you|u)\\s+know|get\\s+back\\s+to\\s+(?:you|u))|" +
        "\\b(?:bhej|bata)\\s*(?:dunga|dungi|doonga|doongi)\\b|भेज\\s*दूंगा|भेज\\s*दूंगी|बता\\s*दूंगा")
    /** Not a promise, not for the owner, or not yet due. */
    private val notAPromise = rx("\\?|\\b(?:if|unless|when|once|after|until|won'?t|can'?t|not|maybe|dreams?|said|did|already|nahi|nhi|nahin|next\\s+(?:week|month)|by\\s+\\d|to\\s+(?!you\\b|u\\b)\\p{Lu}\\p{L}+|with\\s+the|to\\s+the|agar|jab|tab|shayad|bola|boli|tell\\s+him|tell\\s+her|thought|wish|lol|kidding|next\\s+life|" +
        "packing|you\\s+what|a\\s+secret|sabko|this\\s+weekend|weekend|agle|hafte|someday|one\\s+day)\\b|नहीं|[\"“”]|😂|🤣")

    /**
     * Follow-ups a person would make: someone said they WILL do something for the owner, at
     * least [quietMs] ago, and nothing at all has arrived from them since. One line per person,
     * their own words. A promise for a day that has not passed yet is not chased. UnoOne
     * cannot know whether they did it another way (a call, an email) — the brief says so.
     */
    fun promisedToYou(signals: List<Signal>, now: Long, zone: ZoneId = ZoneId.systemDefault(), quietMs: Long = 20L * 60 * 60 * 1000,
                      withinMs: Long = 7L * 24 * 60 * 60 * 1000): List<Promised> {
        val today = day(now, zone)
        // "Nothing since" is judged on EVERYTHING that sender sent, before any filter drops a message.
        return signals.asSequence().filter { isPersonal(it) && now - it.at in 0..withinMs }.map { clean(it) }
            .filter { it.title.isNotBlank() && !it.title.equals("you", true) && it.title.lowercase() !in appNames && !groupTitle.containsMatchIn(it.title) }
            .groupBy { it.title.lowercase() }
            .mapNotNull { (_, rows) ->
                val last = rows.maxByOrNull { it.at } ?: return@mapNotNull null
                if (rows.any { senderPrefix.containsMatchIn(it.text) || broadcast.containsMatchIn(it.text) }) return@mapNotNull null   // a group or a business
                val text = last.text.take(500)
                val forLater = LifeDates.findAll(text, day(last.at, zone), forward = true).any { !it.date.isBefore(today) }
                // "kal" (tomorrow) is not a date LifeDates reads: such a promise is chased only from the day after.
                val quiet = if (Regex("(?i)\\bkal\\b|कल").containsMatchIn(text)) maxOf(quietMs, 44L * 60 * 60 * 1000) else quietMs
                last.takeIf { now - it.at >= quiet && willDo.containsMatchIn(text) && !notAPromise.containsMatchIn(text) && !forLater }
            }
            .sortedBy { it.at }
            .map { Promised(it.title, it.text.take(120), Source(via(it.app), it.at)) }
            .toList()
    }

    private val url = Regex("(?i)\\b(?:https?://|www\\.)\\S+|\\b\\S+\\.(?:com|in|be|ly|gy|me|co)/\\S*")
    private val askShape = rx("\\?|\\b(can\\s+you|could\\s+you|will\\s+you|would\\s+you|let\\s+me\\s+know|call\\s+me|send\\s+me|" +
        "need\\s+(?:you|it|this)|waiting\\s+for|when\\s+will\\s+you|are\\s+you\\s+coming|update\\s+me)\\b|बताओ|बता\\s*दो|कॉल\\s*करो|भेज\\s*दो|kab\\s+aa|bata\\s*do|call\\s+kar")
    /** The sender closed their own ask: a later message that STARTS with ok / thanks / never mind / got it. */
    private val closing = rx("^\\s*(?:ok(?:ay)?|k|thanks?|thank\\s+you|thx|ty|got\\s+it|done|never\\s*mind|nvm|no\\s+worries|leave\\s+it|cool|fine|found\\s+it|👍|🙏)(?![\\p{L}])")
    /** Business broadcasts and automatic lines are not people waiting. */
    private val broadcast = rx("\\b(unsubscribe|reply\\s+stop|t&c|terms\\s+apply|offer|sale|discount|cashback|otp|verification|dear\\s+customer|rate\\s+your|track|your\\s+(?:next\\s+)?order|shop\\s+now|order\\s+now)\\b|\\d+\\s*%|^\\s*reacted\\b")
    /** A group notification: "Group: Sender" in the title, "Sender @ Group", or the text itself starting "Sender: …". */
    private val groupTitle = rx(":|\\s@\\s|\\bgroup\\b")
    // Anything shaped "<up to 32 characters>: " at the start is taken as a group line ("~ Rahul: …", "+91 98…: …", "राहुल: …").
    // A one-to-one message that starts "Update: …" is lost with it — the safe side.
    private val senderPrefix = Regex("^(?:[^:：\\n]{1,32}[:：]\\s|[\\p{L}\\p{M}~ .]{1,32}[:：]\\S)")
    private val countSuffix = rx("\\s*\\(\\d+\\s+(?:new\\s+)?messages?\\)\\s*$")

    /**
     * People who may be waiting for the owner: per WhatsApp sender, their most recent question
     * or request within [withinMs], unless they closed it themselves afterwards. Groups, links,
     * reactions and business broadcasts are left out. UnoOne sees only what ARRIVED — it cannot
     * know whether the owner already replied, and the brief says so.
     */
    fun asks(signals: List<Signal>, now: Long, withinMs: Long = 48L * 60 * 60 * 1000): List<Ask> =
        signals.asSequence().filter { isPersonal(it) && now - it.at in 0..withinMs }
            .map { clean(it) }
            .filter { it.title.isNotBlank() && !it.title.equals("you", true) && it.title.lowercase() !in appNames && !groupTitle.containsMatchIn(it.title) &&
                !senderPrefix.containsMatchIn(it.text) && !broadcast.containsMatchIn(it.text) }
            .groupBy { it.title.lowercase() }
            .mapNotNull { (_, rows) ->
                val ordered = rows.sortedBy { it.at }
                val lastAsk = ordered.lastOrNull { askShape.containsMatchIn(url.replace(it.text.take(500), " ")) } ?: return@mapNotNull null
                if (ordered.any { it.at > lastAsk.at && closing.containsMatchIn(it.text) }) null else lastAsk
            }
            .sortedByDescending { it.at }
            .map { Ask(it.title.take(40), it.text.trim().take(120), Source(via(it.app), it.at)) }
            .toList()
}

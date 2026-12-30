package com.unoone.agent.life

/**
 * Learning from messages — as SUGGESTIONS the owner accepts, never as silent memory.
 *
 * Three steps, built so a small brain cannot do damage (model-agnostic):
 *  1. RULES pick candidates from recent personal WhatsApp messages: a statement (not a
 *     question), not a secret, not a broadcast or group, of a sensible length.
 *  2. The BRAIN, when loaded, answers one closed question per candidate — YES or NO — "does
 *     this give a detail I will need later?". It never writes a word the owner reads; anything
 *     but a leading YES is NO. With no brain loaded, only candidates that name a day or time
 *     are suggested (and the reply says the brain was not used).
 *  3. The OWNER decides: "remember 1", "remember all" or "skip". Only then is anything kept,
 *     quoted word for word as "<sender> told me: <message>".
 *
 * The question in step 2 was measured in the build sandbox on Gemma 3n E2B (llama.cpp, Q4):
 * see sandbox-eval/ in the delivery. That is evidence about the prompt, not about the phone.
 * Pure, JVM-tested.
 */
object MessageLearner {
    data class Candidate(val from: String, val text: String, val at: Long, val namesADay: Boolean, val via: String = "WhatsApp")

    /** A message that names today or tomorrow: shown in "Your day" by itself, never stored. */
    data class Upcoming(val from: String, val text: String, val at: Long, val on: java.time.LocalDate, val via: String)

    sealed interface Ask {
        data object Suggest : Ask
        /** 1-based numbers from the list just shown; empty = all. */
        data class Keep(val numbers: List<Int>) : Ask
        data object Skip : Ask
    }

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val suggest = rx("^(?:what\\s+should\\s+i\\s+remember|anything\\s+(?:worth\\s+remembering|i\\s+should\\s+remember|to\\s+remember)|" +
        "what\\s+did\\s+i\\s+learn(?:\\s+today)?|what\\s+(?:is|was)\\s+worth\\s+remembering|any\\s+new\\s+things?\\s+to\\s+remember|" +
        "learn\\s+from\\s+my\\s+messages|kya\\s+yaad\\s+rakhna\\s+(?:hai|chahiye))$")
    private val keepAll = rx("^(?:remember|keep|save)\\s+(?:all|them\\s+all|all\\s+of\\s+them|everything|both)$")
    private val keepSome = rx("^(?:remember|keep|save)\\s+((?:number\\s+)?\\d{1,2}(?:\\s*(?:,|and|&)\\s*\\d{1,2})*)$")
    private val skip = rx("^(?:skip|skip\\s+(?:them|all|it)|none|none\\s+of\\s+them|no\\s+thanks|don'?t\\s+remember\\s+(?:any|them))$")

    fun parse(input: String): Ask? {
        val clean = input.trim().replace('\u2019', '\'').trimEnd('?', '.', '!').trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty() || clean.length > 60) return null
        if (suggest.matches(clean)) return Ask.Suggest
        if (keepAll.matches(clean)) return Ask.Keep(emptyList())
        keepSome.matchEntire(clean)?.let { m -> return Ask.Keep(Regex("\\d+").findAll(m.groupValues[1]).map { it.value.toInt() }.toList()) }
        if (skip.matches(clean)) return Ask.Skip
        return null
    }

    private val startsLikeChat = rx("^(?:ok(?:ay)?|k|hmm+|haha+|lol|yes|no|yeah|ya|thanks?|thank\\s+you|good\\s+(?:morning|night|evening)|hi|hello|hey|bye|" +
        "missed\\s+(?:voice|video)\\s+call|this\\s+message\\s+was\\s+deleted|forwarded)\\b|^\\P{L}*(?:voice\\s+message|video|photo|audio|sticker|gif|document|image)\\b")
    /** A question even without a question mark ("are you coming tomorrow", "kal aa rahe ho na", "… bata dena"). */
    private val asksSomething = rx("^(?:are|is|can|could|will|would|do|did|does|have|has|shall|should|who|what|when|where|why|how|kya|kab|kaun|kahan)\\b|" +
        "\\b(?:ho\\s+na|hai\\s+na|na\\s*$|bata\\s*(?:na|do|dena)|batao|let\\s+me\\s+know|tell\\s+me\\s+if|kya\\b|ya\\s+nahi|kitne\\s+baje|kab\\b|aaoge|rahe\\s+ho|free\\s+ho|" +
        "(?:you|u)\\s+(?:coming|free|there|reaching)|(?:are|r)\\s+(?:you|u)|which\\s+\\w+\\s+are|what\\s+time|when\\s+are|can\\s+we|isn'?t|aren'?t|any\\s+plans|or\\s+not)\\b|क्या|कितने|कब|रहे\\s+हो|बता\\s*(?:दो|देना)")
    /** A bare 4–8 digit number that is not a year: a code, a PIN or an account fragment. Never suggested. */
    private val bareCode = Regex("(?<![\\d/:.-])(?!20[2-4]\\d(?!\\d))\\d{4,8}(?![\\d/:.-])")
    private val money = rx("(?:₹|\\brs\\.?|\\binr)\\s*\\d|\\d\\s*(?:rs|rupees|k|lakh|lac)\\b|\\b(?:emi|rent|due|pay|paid|payment|loan|fees?|paise|paisa|thousand|hazaar|hazar|lakh|de\\s+dena|de\\s+do)\\b")
    private val automatic = rx("\\b(?:no-?reply|do\\s+not\\s+reply|newsletter|unsubscribe|dear\\s+customer|your\\s+(?:order|package|ticket|booking)|otp|verification|statement|invoice|receipt|bill|" +
        "%\\s*off|offer|sale|pre-?approved|top\\s+stories|appeared\\s+in|pnr|booked|messages\\s+from|new\\s+jobs|digest|free\\s+delivery|free\\s+\\w+|webinar|register|recharge|" +
        "buy\\s+\\d|get\\s+\\d|get\\s+your|hurry|ends\\s+today|start(?:s)?\\s+tomorrow|tonight\\s+only|today\\s+only|extra\\s+data|test\\s+drive|new\\s+messages)\\b")
    private val link = Regex("(?i)https?://|www\\.")

    /**
     * Step 1. Recent personal messages that COULD hold something to remember. [personal] is
     * already limited to one-to-one WhatsApp chats (no groups, broadcasts or reactions).
     */
    fun candidates(personal: List<LifeFacts.Signal>, now: Long, zoneToday: java.time.LocalDate, alreadyKnown: Set<String> = emptySet(),
                   withinMs: Long = 7L * 24 * 60 * 60 * 1000, max: Int = 8, perSender: Int = 3): List<Candidate> =
        personal.asSequence().filter { now - it.at in 0..withinMs }
            .map { it.copy(text = it.text.trim().replace(Regex("\\s+"), " ")) }
            .filter { s ->
                s.text.length in 12..200 && s.text.count { it == ' ' } >= 2 && !s.text.contains('?') && !asksSomething.containsMatchIn(s.text) && !link.containsMatchIn(s.text) &&
                    !bareCode.containsMatchIn(s.text) && !LivingMemory.isSecret(factText(s.title, s.text)) &&
                    !startsLikeChat.containsMatchIn(s.text) && !LivingMemory.isSecret(s.text) && s.text.any(Char::isLetter) &&
                    // Money messages belong to the bills lane, and automatic mail is not a person talking.
                    !money.containsMatchIn(s.text) && !automatic.containsMatchIn(s.title + " " + s.text)
            }
            .distinctBy { it.title.lowercase() + "|" + it.text.lowercase() }
            .filter { factText(it.title, it.text).lowercase() !in alreadyKnown }
            .sortedByDescending { it.at }
            // No one chat may fill the list: at most [perSender] from each sender, newest first.
            .groupBy { it.title.lowercase() }.values.flatMap { it.take(perSender) }.sortedByDescending { it.at }.take(max)
            .map { Candidate(it.title.take(40), it.text, it.at, LifeDates.findAll(it.text, zoneToday, forward = true).isNotEmpty() || clockTime.containsMatchIn(it.text), LifeFacts.via(it.app)) }
            .toList()

    /**
     * Learned by itself, with no brain and nothing stored: personal messages from the last week
     * that name TODAY or TOMORROW ("My flight lands Friday 6pm", read on Thursday or Friday).
     * The day is worked out from the day the message arrived. Shown in "Your day" with its sender.
     */
    fun upcoming(personal: List<LifeFacts.Signal>, now: Long, zone: java.time.ZoneId, withinMs: Long = 7L * 24 * 60 * 60 * 1000, max: Int = 5): List<Upcoming> {
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        // Chats only (mail is mostly automatic), and only a message that looks ahead and names exactly ONE day.
        val chats = personal.filter { LifeFacts.isPersonal(it) }
        // If the same person later called something off, none of their earlier plans is shown: UnoOne cannot tell which one.
        val calledOffAt = chats.filter { calledOff.containsMatchIn(it.text) }.groupBy { it.title.lowercase() }.mapValues { e -> e.value.maxOf { it.at } }
        return candidates(chats, now, today, withinMs = withinMs, max = 50, perSender = 50).mapNotNull { c ->
            if ((calledOffAt[c.from.lowercase()] ?: Long.MIN_VALUE) > c.at) return@mapNotNull null
            if (lookingBack.containsMatchIn(c.text) || calledOff.containsMatchIn(c.text)) return@mapNotNull null
            // A day word alone is chatter ("Not feeling well today"). A plan names a time or something that happens.
            if (!clockTime.containsMatchIn(c.text) && !planWord.containsMatchIn(c.text)) return@mapNotNull null
            val sent = java.time.Instant.ofEpochMilli(c.at).atZone(zone).toLocalDate()
            val days = LifeDates.findAll(c.text, sent, forward = true)
            val day = days.map { it.date }.distinct().singleOrNull() ?: return@mapNotNull null
            // "See you Monday" said ON a Monday: this Monday or next? Not shown rather than guessed.
            if (days.any { it.phrase.lowercase() == sent.dayOfWeek.name.lowercase() }) return@mapNotNull null
            if (day == today || day == today.plusDays(1)) Upcoming(c.from, c.text, c.at, day, c.via) else null
        }.sortedWith(compareBy({ it.on }, { -it.at })).take(max)
    }

    /** Talking about the past, or an idiom, not a plan ("had a great time on Monday", "aaj kal busy hoon", "kids today", "not today"). */
    private val lookingBack = rx("\\b(?:had|was|were|went|came|did|missed|enjoyed|loved|amazing|great\\s+time|last\\s+\\w+|yesterday|aaj\\s+kal|aaj-kal|kids\\s+today|these\\s+days|" +
        "not\\s+today|not\\s+tomorrow|nowadays|reached|saw|got|met|finished|landed|just|dekha|thak|gay[ia]|tha|thi|nahi|nahin|never|live\\s+for|blues|" +
        "india\\s+today|aaj\\s+tak|ruby\\s+tuesday)\\b|\\b\\w+(?:day)'s\\b|नहीं")
    private val planWord = rx("\\b(?:meet|meeting|see\\s+you|come|coming|arriv\\w+|reach\\w*|leave|leaving|dinner|lunch|breakfast|flight|train|bus|appointment|interview|exam|test|class|party|" +
        "wedding|function|puja|pooja|show|movie|match|visit|pick\\w*|drop\\w*|deliver\\w*|call\\s+at|opens?|closes?|closed|starts?|deadline|submit|aana|jana|milna|nikalna|pahunch\\w*)\\b|बजे|आना|मिलना")
    private val calledOff = rx("\\b(?:cancel\\w*|cannot|can'?t|wish\\s+i|postponed|not\\s+coming|won'?t|no\\s+tomorrow|another\\s+day|not\\s+feeling|traffic|garmi|boring|unable|don'?t|do\\s+not|called\\s+off|is\\s+off|" +
        "not\\s+meet|mat\\s+aana|mat\\s+aao|today\\s+show)\\b|मत")
    private val clockTime = rx("\\b\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)\\b|\\b\\d{1,2}:\\d{2}\\b|\\b\\d{1,2}\\s+baje\\b|\\d{1,2}\\s*बजे")

    /** Step 2. The one closed question. Frozen: it is the wording that was measured. */
    fun question(message: String): String =
        "Someone sent me this chat message. Should I save it as a note for later?\n" +
            "Say YES only if it gives a detail I will need in the future: an upcoming date or time, a plan or a change of plan, " +
            "an address or place to go, or a contact or ID detail.\n" +
            "Say NO if it is small talk, a feeling, an opinion, or something that already happened.\n" +
            "Answer with one word: YES or NO.\n\nMessage: \"" + message.replace('"', '\'').take(200) + "\""

    /** Anything but a leading YES is NO — a rambling or empty answer never becomes a suggestion. */
    fun saidYes(answer: String?): Boolean = answer?.trim()?.trimStart('"', '\'', '*', ' ')?.uppercase()?.let {
        it.startsWith("YES") && (it.length == 3 || !it[3].isLetter()) && !Regex("\\bNO\\b").containsMatchIn(it)   // "YES or NO" is an echo, not an answer
    } == true

    /** What is kept if the owner accepts: the sender and the message, word for word. */
    fun factText(from: String, text: String): String = "$from told me: $text"

    fun listReply(shown: List<Candidate>, brainUsed: Boolean, whenLabel: (Long) -> String): String {
        if (shown.isEmpty()) return "I found nothing to suggest from your recent messages." +
            if (brainUsed) "" else " (My on-device brain was not used, so I only looked for messages that name a day or a time.)"
        return "From your recent messages, these may be worth remembering:\n" +
            shown.mapIndexed { i, c -> "${i + 1}. ${c.from}: \"${c.text}\"  (${c.via}, ${whenLabel(c.at)})" }.joinToString("\n") +
            "\nSay \"remember ${if (shown.size == 1) "1" else "1 and 2"}\", \"remember all\" or \"skip\". Nothing is kept until you say so." +
            if (brainUsed) "" else "\n(My on-device brain was not used, so these are only the messages that name a day or a time.)"
    }
}

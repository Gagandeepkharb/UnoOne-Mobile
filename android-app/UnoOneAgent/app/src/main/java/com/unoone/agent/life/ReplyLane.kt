package com.unoone.agent.life

/**
 * The reply lane: "reply to Amma saying I'll call at six" prepares a WhatsApp reply to the
 * person who wrote to you. It only REWRITES the sentence into the existing "draft a whatsapp
 * to … saying …" command, so the same safety checks and confirmation apply and nothing is
 * ever sent by UnoOne: the draft opens in WhatsApp and you press send.
 *
 * It must never pick the wrong person (independent review 9), so it is strict:
 *  - the name is everything between "reply to" and the word "saying" (or a colon) — commas,
 *    "with" and "that" are part of names and never split them;
 *  - the name must be one sender's full name as shown, or a first name that NO OTHER person
 *    who messaged you in the last week shares — on any chat app, counted before any filtering;
 *  - words that are not names ("all", "that", "him", "the email") never resolve.
 * Otherwise the sentence is left alone. Pure, JVM-tested.
 */
object ReplyLane {
    data class Reply(val to: String, val text: String)

    private val NOT_A_NAME = setOf("all", "everyone", "everybody", "that", "this", "it", "him", "her", "them", "the", "dr", "mr", "mrs", "ms", "family", "school",
        "group", "team", "office", "the email", "the mail", "this message", "that message", "the message", "the group")
    private val firstWord = Regex("^[\\p{L}\\p{M}]+")

    /** The first reading of the sentence (name up to the first "saying" or colon). */
    fun parse(input: String): Reply? = candidates(input).firstOrNull()

    private val lead = Regex("^(?:please\\s+)?(?:reply|respond|write\\s+back)\\s+to\\s+", RegexOption.IGNORE_CASE)
    private val split = Regex("\\s*(?:\\bsaying\\b\\s*:?|:)\\s*", RegexOption.IGNORE_CASE)

    /**
     * Every way the sentence can be read: a name may itself contain "saying" or a colon
     * ("Grace Saying Church", "Rahul: Office"), so each split point is a candidate.
     */
    fun candidates(input: String): List<Reply> {
        val clean = input.trim().replace(Regex("\\s+"), " ")
        val start = lead.find(clean)?.range?.last?.plus(1) ?: return emptyList()
        val rest = clean.substring(start)
        return split.findAll(rest).mapNotNull { m ->
            val to = rest.substring(0, m.range.first).trim(); val text = rest.substring(m.range.last + 1).trim()
            if (to.length in 1..40 && to.any(Char::isLetter) && to.lowercase() !in NOT_A_NAME && text.length in 1..500) Reply(to, text) else null
        }.toList()
    }

    /** The one reading that names exactly one person; null when none does or when two readings name different people. */
    fun resolveAll(input: String, signals: List<LifeFacts.Signal>, now: Long): Pair<String, Reply>? {
        val all = candidates(input)
        val titles = signals.filter { now - it.at in 0..7L * 24 * 60 * 60 * 1000 && LifeFacts.isPersonal(it) }.map { norm(LifeFacts.tidyTitle(it.title)) }.toSet()
        // A reading that names a real title which cannot be replied to (a group, or several people) means the owner may
        // have meant that one: then nobody is chosen.
        if (all.any { norm(it.to) in titles && resolve(it.to, signals, now) == null }) return null
        return all.mapNotNull { r -> resolve(r.to, signals, now)?.let { it to r } }.distinctBy { it.first }.singleOrNull()
    }

    private fun norm(s: String) = java.text.Normalizer.normalize(s.replace('\u00A0', ' '), java.text.Normalizer.Form.NFC).trim().lowercase().replace(Regex("\\s+"), " ")

    /** The one WhatsApp sender [name] points at, as their name is shown — or null when none or several could be meant. */
    fun resolve(name: String, signals: List<LifeFacts.Signal>, now: Long, withinMs: Long = 7L * 24 * 60 * 60 * 1000): String? {
        val want = norm(name)
        if (want in NOT_A_NAME) return null
        val recent = signals.filter { now - it.at in 0..withinMs }
        // Who can be replied to: one-to-one WhatsApp senders. Who could be MEANT: every title seen on any chat app, unfiltered.
        val reachable = LifeFacts.personalMessages(recent.filter { LifeFacts.via(it.app) == "WhatsApp" }).map { it.title }.distinct()
        val everyone = recent.filter { LifeFacts.isPersonal(it) }.map { LifeFacts.tidyTitle(it.title) }.filter { it.isNotBlank() }.distinct()
        reachable.filter { norm(it) == want }.let { exact ->
            if (exact.size == 1 && everyone.count { norm(it) == want } == 1) return exact.single()
            if (exact.isNotEmpty()) return null
        }
        if (want.contains(' ') || want.length < 3) return null
        fun first(title: String) = firstWord.find(norm(title))?.value
        val sameFirst = everyone.filter { first(it) == want }
        return sameFirst.singleOrNull()?.takeIf { it in reachable }
    }

    /** The command the rule parser already understands. */
    fun command(to: String, text: String): String = "draft a whatsapp to $to saying $text"
}

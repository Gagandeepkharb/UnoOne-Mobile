package com.unoone.agent.life

import java.time.LocalDateTime
import java.util.Locale

/**
 * The Keeper: notes and reminders in one sentence, with no forms.
 *
 *   "remind me to call the bank tomorrow at 5"        → a timed reminder, exact
 *   "remind me when Rahul messages to ask about rent"  → a reminder tied to something the phone sees
 *   "note that the plumber quoted 4,500"               → a note
 *   "what did I note about the plumber?"               → the note itself, word for word
 *   "what are my reminders" · "done" · "snooze 1 hour" · "cancel that"
 *
 * This file is the reading and the wording only: fixed rules, no model, no Android. A sentence that is
 * not clearly for the Keeper returns null and the rest of UnoOne handles it exactly as before.
 */
object Keeper {
    sealed interface Trigger {
        data class MessageFrom(val name: String) : Trigger
        data object MoneyIn : Trigger
        data object Charging : Trigger
        data object Unlock : Trigger
    }

    sealed interface Ask {
        /** [body] still holds the time words; [WhenParser] reads them. */
        data class Remind(val body: String) : Ask
        data class RemindWhen(val title: String, val trigger: Trigger) : Ask
        /** Something that looks like a trigger but cannot be seen by a phone that stays offline. */
        data class CannotTell(val what: String) : Ask
        data class Note(val text: String) : Ask
        data class FindNotes(val about: String) : Ask
        data object ListReminders : Ask
        /** Empty [what] = the reminder that was just shown. */
        data class Done(val what: String) : Ask
        data class Snooze(val whenText: String) : Ask
        /** Empty [what] = the reminder that was just made. */
        data class Cancel(val what: String) : Ask
    }

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private const val WHEN = "(?:when|once|as\\s+soon\\s+as|whenever|the\\s+moment|next\\s+time|jab)"
    private const val NAME = "([\\p{L}][\\p{L} .'\\-]{0,38}?)"

    /** The older exact form keeps its own workflow, untouched. */
    private val legacyIso = rx("^remind me (?:to )?.+? on \\d{4}-\\d{2}-\\d{2} at \\d{2}:\\d{2}\\b")
    private val remindLead = rx("^(?:please\\s+|hey\\s+|ok(?:ay)?\\s+|can\\s+you\\s+|could\\s+you\\s+)?(?:remind\\s+me\\b|set\\s+(?:a\\s+|an\\s+)?reminder\\b|add\\s+(?:a\\s+)?reminder\\b|reminder\\s*[:,\\-]|reminder\\s+(?=(?:to|for|at|on|in|tomorrow|today|tonight|every)\\b))[:,]?\\s*(.*)$")
    /** "remind me how to…", "remind me what…": a question for the rest of UnoOne, never something to save. */
    private val question = rx("^(?:how|what|why|who|whom|where|which|whether|if)\\b")
    /** "Rahul ko yaad dila do" asks to remind someone else — not this lane. */
    private val remindSomeoneElse = rx("(?<!mujh)(?<!mujhe)\\b(?!mujhe\\b|mujhko\\b|mujh\\b)[\\p{L}]+\\s+ko\\s+yaad\\s+dila")
    private val yaadDila = rx("\\b(?:mujhe\\s+|mujhko\\s+)?yaad\\s+dila(?:na|o|do|iye|ana)?(?:\\s+dena|\\s+do)?\\b")

    private val fromPerson = rx("\\b$WHEN\\s+(?:i\\s+(?:get|receive)\\s+(?:a\\s+|an\\s+)?(?:message|text|reply|whatsapp|answer)\\s+from|i\\s+hear\\s+(?:back\\s+)?from)\\s+$NAME(?=\\s+(?:to|that|about)\\b|\\s*[,.;]|\\s*$)")
    private val personVerb = rx("\\b$WHEN\\s+$NAME\\s+(?:messages|texts|pings|replies|whatsapps|writes|responds|answers|msgs)(?:\\s+(?:me|back))?\\b")
    private val money = rx("\\b(?:$WHEN|after)\\s+(?:(?:my\\s+|the\\s+)?(?:salary|pay|payment|money|refund|amount)\\s+(?:comes|arrives|is\\s+credited|gets\\s+credited|hits|lands|is\\s+received)(?:\\s+in)?|i\\s+(?:get\\s+paid|get\\s+(?:my\\s+)?(?:salary|payment|refund)|receive\\s+(?:money|(?:a\\s+|the\\s+)?payment|my\\s+salary)))\\b")
    private val charging = rx("\\b$WHEN\\s+(?:i\\s+)?(?:plug\\s+in|connect|put)\\s+(?:the\\s+|my\\s+)?(?:charger|phone)(?:\\s+(?:in|on)(?:\\s+to)?\\s+charg\\w+|\\s+to\\s+(?:the\\s+)?charger?)?|\\b$WHEN\\s+(?:the\\s+|my\\s+)?phone\\s+(?:is|starts|goes\\s+on)\\s+charg\\w+|\\b$WHEN\\s+i\\s+(?:charge|start\\s+charging)\\s+(?:the\\s+|my\\s+)?phone")
    private val unlock = rx("\\b$WHEN\\s+i\\s+(?:next\\s+)?(?:unlock|pick\\s+up|open|use|look\\s+at)(?:\\s+(?:the\\s+|my\\s+)?phone)?(?:\\s+next)?(?=\\s|[,.;]|$)")
    private val place = rx("\\b$WHEN\\s+i(?:'m|\\s+am)?\\s+(?:reach|get\\s+to|get\\s+home|get\\s+back|arrive|leave|at|in|near|come\\s+home|enter|land|pass)\\b[^,.;]*")
    private val otherWhen = rx("\\b$WHEN\\s+(?:[\\p{L} .'\\-]{1,30}?\\s+(?:calls|rings|phones)(?:\\s+(?:me|back))?\\b|i\\s+(?:call|talk\\s+to|speak\\s+to|meet|see)\\b|it\\s+(?:rains|stops)|the\\s+(?:meeting|call|match|show|class)\\s+(?:ends|starts|is\\s+over)|i\\s+(?:finish|wake\\s+up|sleep|eat|am\\s+free|'m\\s+free))\\b[^,.;]*")
    private val notAName = setOf("i", "it", "he", "she", "they", "we", "you", "someone", "somebody", "anyone", "anybody", "everyone", "the", "this", "that", "my", "a", "an")

    private val note = rx("^(?:please\\s+)?(?:note\\s+that|note\\s+down(?:\\s+that)?|note\\s*:|take\\s+a\\s+note(?:\\s+that|\\s*:)?|make\\s+a\\s+note(?:\\s+that|\\s+of|\\s*:)?|write\\s+(?:this|it)\\s+down\\s*:?(?:\\s+that)?|write\\s+down\\s+that|jot\\s+this\\s+down\\s*:?(?:\\s+that)?|jot\\s+down\\s+that|note\\s+kar(?:\\s+lo|o|\\s+lena)?(?:\\s+ki)?|likh\\s+lo(?:\\s+ki)?)\\s+(.+)$")
    private val findNotes = rx("^(?:what\\s+did\\s+i\\s+(?:note|write|jot)(?:\\s+down)?\\s+(?:about|on|for|regarding)|what\\s+do\\s+my\\s+notes\\s+say\\s+(?:about|on|regarding)|what(?:'s|\\s+is)\\s+in\\s+my\\s+notes\\s+(?:about|on|regarding))\\s+(.+?)\\??$")
    private val listReminders = rx("^(?:what(?:'s|\\s+is|\\s+are)\\s+(?:my\\s+|the\\s+)?(?:pending\\s+|upcoming\\s+)?reminders|(?:show|list|read|tell)\\s+(?:me\\s+)?(?:my\\s+|the\\s+)?(?:pending\\s+|upcoming\\s+)?reminders|what\\s+reminders\\s+do\\s+i\\s+have|(?:do\\s+i\\s+have\\s+)?any\\s+reminders(?:\\s+for\\s+(?:today|tomorrow|this\\s+week))?|my\\s+reminders|(?:pending|upcoming)\\s+reminders|what\\s+(?:have|did)\\s+i\\s+ask(?:ed)?\\s+you\\s+to\\s+remind\\s+me(?:\\s+(?:about|of))?|mere\\s+reminders?(?:\\s+(?:batao|dikhao))?)\\s*\\??$")
    private val doneBare = rx("^(?:done|did\\s+it|i\\s+did\\s+it|it(?:'s|\\s+is)\\s+done|finished|completed|ho\\s+gaya|kar\\s+diya|kar\\s+liya)\\s*[.!]?$")
    private val doneNamed = rx("^(?:(?:mark|tick)\\s+(?:off\\s+)?(?:the\\s+)?(?:reminder\\s+)?(?:(?:to|about|for)\\s+)?(.+?)\\s+(?:as\\s+|off\\s+as\\s+)?done|done\\s+with\\s+(?:the\\s+)?(.+?)|(?:the\\s+)?reminder\\s+(?:to|about|for)\\s+(.+?)\\s+is\\s+done)\\s*[.!]?$")
    /** Only whole sentences: "snooze", "snooze 1 hour", "remind me again in 10 minutes", "remind me later", "later", "not now". */
    private val snooze = rx("^(?:snooze|remind\\s+me\\s+again|remind\\s+me\\s+later)(?:\\s+(?:it|that|this))?(?:\\s+(?:for|by|until|till|to|in|at)\\b)?\\s*(.*?)\\s*[.!]?$")
    private val snoozeBare = rx("^(?:later|not\\s+now|baad\\s+mein)\\s*[.!]?$")
    private val cancelThat = rx("^(?:cancel|undo|delete|remove)\\s+(?:that|it|this)(?:\\s+reminder)?\\s*[.!]?$|^never\\s+mind\\s*[.!]?$")
    private val cancelNamed = rx("^(?:cancel|delete|remove|stop|clear)\\s+(?:the\\s+|my\\s+)?reminder(?:\\s+(?:to|about|for|on))?\\s+(.+?)\\s*[.!]?$")

    /** True when [text] is a time and nothing else ("1 hour", "tomorrow 9", "in 10 minutes"). */
    fun isBareTime(text: String, now: LocalDateTime = LocalDateTime.now()): Boolean =
        listOf(text, "in $text").any { c -> WhenParser.parse(c, now)?.let { !it.unclear && it.rest.length <= 3 } == true }

    private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim().trim(',', ';', ':', '-', '–').trim()

    fun parse(input: String): Ask? {
        val text = clean(input.replace('’', '\'').replace('‘', '\''))
        if (text.isEmpty() || text.length > 500) return null
        if (legacyIso.containsMatchIn(text)) return null
        listReminders.find(text)?.let { return Ask.ListReminders }
        findNotes.find(text)?.let { return Ask.FindNotes(clean(it.groupValues[1])) }
        // A sentence that ends as a question is not something to write down.
        note.find(text)?.let { m -> return clean(m.groupValues[1]).takeIf { it.length >= 2 && !text.endsWith("?") }?.let(Ask::Note) }
        if (doneBare.matches(text)) return Ask.Done("")
        doneNamed.find(text)?.let { m -> return Ask.Done(clean(m.groupValues.drop(1).first { it.isNotEmpty() })) }
        if (cancelThat.matches(text)) return Ask.Cancel("")
        cancelNamed.find(text)?.let { m -> return Ask.Cancel(clean(m.groupValues.drop(1).first { it.isNotEmpty() })) }
        // "snooze 1 hour" / "remind me again in 10 minutes" / "later". The words after it must be a time and nothing else:
        // "remind me again tomorrow to call mom" is a new reminder, and "snooze the alarm" is not for this lane.
        if (snoozeBare.matches(text)) return Ask.Snooze(if (text.startsWith("later", true)) "later" else "")
        snooze.find(text)?.let { m ->
            val tail = clean(m.groupValues[1])
            if (tail.isEmpty()) return Ask.Snooze(if (text.contains("later", true)) "later" else "")
            if (isBareTime(tail)) return Ask.Snooze(tail)
            if (text.startsWith("snooze", true)) return null
        }
        if (remindSomeoneElse.containsMatchIn(text)) return null

        val body: String = remindLead.find(text)?.let { clean(it.groupValues[1]) }
            ?: yaadDila.find(text)?.let { clean(clean(text.removeRange(it.range)).replace(Regex("(?i)^ki\\s+|\\s+ki$"), "")) }
            ?: return null
        if (question.containsMatchIn(body) || (text.endsWith("?") && !body.contains(Regex("(?i)\\bto\\b")))) return null

        fun title(without: IntRange): String = clean(clean(body.removeRange(without)).replace(Regex("(?i)^(?:to|that|about|ki)\\s+"), "").replace(Regex("(?i)\\s+(?:to|and|then)$"), ""))
        for (r in listOf(fromPerson, personVerb)) {
            val m = r.find(body) ?: continue
            val name = clean(m.groupValues[1])
            if (name.lowercase(Locale.ROOT).split(' ').first() in notAName || name.length < 2) continue
            return Ask.RemindWhen(title(m.range), Trigger.MessageFrom(name))
        }
        money.find(body)?.let { return Ask.RemindWhen(title(it.range), Trigger.MoneyIn) }
        charging.find(body)?.let { return Ask.RemindWhen(title(it.range), Trigger.Charging) }
        unlock.find(body)?.let { return Ask.RemindWhen(title(it.range), Trigger.Unlock) }
        place.find(body)?.let { return Ask.CannotTell(clean(it.value)) }
        otherWhen.find(body)?.let { return Ask.CannotTell(clean(it.value)) }
        return Ask.Remind(body)
    }

    // ---------------- matching a reminder by what the owner calls it ----------------

    private val filler = setOf("the", "a", "an", "my", "to", "for", "about", "of", "on", "in", "at", "and", "reminder", "remind", "me", "that", "this", "it", "please", "one", "is", "with")
    private fun words(s: String): Set<String> = Regex("[\\p{L}\\p{N}]+").findAll(s.lowercase(Locale.ROOT)).map { it.value }.filter { it !in filler }.toSet()

    /** Titles that contain every meaningful word the owner used. Empty when the owner's words say nothing. */
    fun <T> matching(what: String, items: List<T>, title: (T) -> String): List<T> {
        val asked = words(what)
        if (asked.isEmpty()) return emptyList()
        return items.filter { item -> val t = words(title(item)); asked.all { a -> t.any { it == a || (a.length >= 4 && it.startsWith(a)) } } }
    }

    // ---------------- bills: a reminder that the phone can see being done ----------------

    private val payWord = rx("\\b(?:pay|paying|bhar\\w*|recharge|clear|settle)\\b")
    private val notMyPayment = rx("\\b(?:collect|receive|get|ask\\s+for|remind\\s+\\w+\\s+to\\s+pay|check|download|dispute|query)\\b")
    /** True when [title] is about the owner paying something — the only kind a payment message may close. */
    fun isPayment(title: String): Boolean = payWord.containsMatchIn(title) && !notMyPayment.containsMatchIn(title)

    // ---------------- wording ----------------

    const val MAX_TITLE = 160
    /** Why a saved reminder cannot be shown — or OK. */
    enum class Show { OK, NOTIFICATIONS_OFF, PAUSED, UNOONE_OFF }
    fun saved(title: String, at: LocalDateTime, now: LocalDateTime, repeat: WhenParser.Repeat, assumed: List<String>, show: Show): String = buildString {
        append("I'll remind you ").append(WhenParser.say(at, now))
        if (repeat != WhenParser.Repeat.NONE) append(", then ").append(WhenParser.say(repeat, at))
        append(": \"").append(title).append("\".")
        if (assumed.isNotEmpty()) append(" I took ").append(assumed.joinToString("; ")).append('.')
        when (show) {
            Show.OK -> Unit
            Show.NOTIFICATIONS_OFF -> append(' ').append(NOT_SHOWABLE)
            Show.PAUSED -> append(' ').append(PAUSED)
            Show.UNOONE_OFF -> append(' ').append(OFF_NOT_SHOWN)
        }
        append(" Say \"cancel that\" to undo.")
    }
    const val NOT_SHOWABLE = "Notifications are off for UnoOne, so it is saved but I cannot show it. Turn notifications on for UnoOne in the phone's settings."
    const val PAUSED = "You paused reminders, so it is saved but will not be shown until you resume them in Reminders."
    const val OFF_NOT_SHOWN = "UnoOne is switched off, so it is saved but will not be shown until you switch it on."
    const val UNSURE = "I could not be sure of the time in that, so I saved nothing. Say it plainly — \"tomorrow at 5\", \"on Friday at 9 am\", \"in 20 minutes\", \"every Monday at 9\"."
    const val VOICE_LOCKED = "Voice lock is on, so I can't change notes or reminders by voice. Type it, or turn voice lock off by typing."
    fun alreadyDone(title: String, next: String?) = "\"$title\" is already marked done." + (next?.let { " Next one $it." } ?: "")
    const val ASK_WHEN = "When should I remind you? For example: \"in an hour\", \"this evening\", \"tomorrow at 9\"."
    const val ASK_WHAT = "Remind you about what?"
    const val PAST = "That time has already passed. Tell me a time that is still ahead."
    const val CANNOT_READ_TIME = "I could not read a time in that. Say it like \"tomorrow at 5\", \"in 20 minutes\" or \"every Monday at 9\"."
    const val TOO_MANY = "You already have 500 reminders. Delete some old ones in Reminders first."
    const val OFF = "UnoOne is switched off, so I did not save that."
    fun cannotTell(what: String) = "I can't tell \"$what\" — that needs something this phone cannot see while staying offline. " +
        "I can remind you at a time, or when someone messages you, when money comes in, when you plug in the charger, or when you next unlock the phone."
    fun savedWhen(title: String, trigger: Trigger): String = "I'll remind you ${whenText(trigger)}: \"$title\". Say \"cancel that\" to undo."
    fun whenText(t: Trigger): String = when (t) {
        is Trigger.MessageFrom -> "when ${t.name} messages you"
        Trigger.MoneyIn -> "when a message says money has come into your account"
        Trigger.Charging -> "when you plug in the charger"
        Trigger.Unlock -> "when you next unlock the phone"
    }
    const val NEEDS_ACCESS = "I can only see messages after you give UnoOne notification access. I saved it; it starts working once access is on."
    fun noted(text: String, shownOn: String?): String = "Noted: \"$text\"." + (shownOn?.let { " I'll bring it up in Your day $it." } ?: "")
    fun noNotes(about: String) = "I have no note about \"$about\"."
    const val NO_REMINDERS = "You have no reminders waiting."
    const val NOTHING_TO_MARK = "I don't see a reminder that matches. Say \"what are my reminders\" to hear them."
    fun which(titles: List<String>) = "Which one? " + titles.take(5).mapIndexed { i, t -> "${i + 1}. \"$t\"" }.joinToString(" ") + " Say it with a few more of its words."
    fun done(title: String, next: String?) = "Done: \"$title\"." + (next?.let { " Next one $it." } ?: "")
    fun cancelled(title: String) = "Cancelled: \"$title\"."
    fun snoozed(title: String, until: String) = "I'll remind you again $until: \"$title\"."
    const val CHANGED = "That reminder changed just now. Say it again."
}

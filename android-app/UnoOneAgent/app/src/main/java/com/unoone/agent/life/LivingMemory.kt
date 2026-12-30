package com.unoone.agent.life

import java.time.LocalDate
import java.time.ZoneId

/**
 * Living memory: things the owner TELLS UnoOne to remember, kept in the owner's own words
 * with when they were said — and UPDATED, not duplicated, when the owner later states the
 * same thing with a new value.
 *
 * It runs before the brain, so it is deliberately strict (two independent reviews,
 * 2026-11-16). The rules, in one place:
 *  - STORE only on "remember that …" (or "remember, X is Y").
 *  - REPLACE silently only when the new sentence has exactly the same subject as an old one
 *    AND both values are a number, time or date ("my locker is 14" → "my locker is 22").
 *    Same subject with any other kind of value ("Priya is my sister" / "Priya is
 *    vegetarian") keeps BOTH and offers: say "replace it".
 *  - ANSWER an ordinary question only when the question names the whole subject of one
 *    remembered sentence and every word of the question is in that sentence.
 *  - FORGET only an exact sentence or a fully named subject; forgetting really deletes.
 *  - A request to DO something is never a memory command.
 *  - The owner's sentence is quoted, never rewritten.
 * Deterministic, no model. Pure, JVM-tested.
 */
object LivingMemory {
    enum class Status { ACTIVE, REPLACED }

    data class Fact(
        val id: Long,
        val text: String,
        val toldAt: Long,
        val status: Status = Status.ACTIVE,
        /** For an ACTIVE fact that replaced an older one: the sentence it replaced. */
        val previous: String = "",
    )

    sealed interface Ask {
        /** [also] = "remember also that …": add without replacing anything. */
        data class Remember(val text: String, val also: Boolean = false) : Ask
        data class Correct(val text: String) : Ask
        data class Forget(val query: String) : Ask
        /**
         * [told] = the owner asked about what THEY said. [honestNothing] = "what did I tell you
         * about X": an honest "you haven't told me" is the answer; otherwise no match → not for
         * this lane.
         */
        data class Recall(val query: String, val told: Boolean, val honestNothing: Boolean = false) : Ask
        data object ListAll : Ask
        /** "replace it" — accepts the offer made by the previous "remember that …". */
        data object ReplaceOffered : Ask
    }

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val rememberThat = rx("^(?:please\\s+)?(?:remember|keep\\s+in\\s+mind|don'?t\\s+forget|yaad\\s+rakh(?:o|na)?|याद\\s+रखो|याद\\s+रखना)(\\s+also)?\\s+(?:that|ki|कि)\\s+(.+)$")
    private val rememberBare = rx("^(?:please\\s+)?remember[,:]?\\s+(.+)$")
    private val correct = rx("^(?:actually|correction)[,:]?\\s+(.+)$")
    private val forget = rx("^(?:please\\s+)?forget\\s+(?:that|about|what\\s+i\\s+(?:said|told\\s+you)\\s+about)\\s+(.+)$")
    private val toldAbout = rx("^(?:what\\s+did\\s+i\\s+(?:tell|say\\s+to)\\s+you|what\\s+have\\s+i\\s+told\\s+you|do\\s+you\\s+remember\\s+what\\s+i\\s+(?:said|told\\s+you))\\s+about\\s+(.+)$")
    private val rememberAbout = rx("^what\\s+do\\s+you\\s+remember\\s+about\\s+(?!me$)(.+)$")
    private val listAll = rx("^(?:what\\s+do\\s+you\\s+remember(?:\\s+about\\s+me)?|what\\s+have\\s+i\\s+(?:told\\s+you|asked\\s+you\\s+to\\s+remember)|" +
        "show\\s+(?:me\\s+)?(?:what\\s+you\\s+remember|my\\s+memory|your\\s+memory))$")
    private val replaceIt = rx("^(?:yes[,]?\\s+)?(?:please\\s+)?replace\\s+(?:it|that|the\\s+old\\s+one)(?:\\s+please)?$")
    private val question = rx("^(?:what|what's|whats|when|where|who|whose|which|how)\\b.+")
    private const val VERBS = "draft|email|mail|send|message|text|call|book|order|buy|pay|open|search|google|remind|schedule|set|create|make|write|" +
        "delete|renew|download|install|play|share|forward|reply|tell|ask|show|find|check|look"
    /** A sentence that asks UnoOne to DO something is never a memory question. */
    private val actionWord = rx("\\b(?:$VERBS|online|can\\s+you|could\\s+you|would\\s+you|will\\s+you|please|how\\s+do\\s+i|how\\s+to|how\\s+can\\s+i)\\b")
    private val startsWithVerb = rx("^(?:please\\s+)?(?:$VERBS)\\b")
    /** "…, play it" / "…, book a table": a statement followed by an instruction is an instruction. */
    private val thenInstruction = rx("(?:[,;]\\s*(?:and\\s+|then\\s+|so\\s+)?|\\s(?:and|then)\\s+)(?:please\\s+)?(?:$VERBS)\\b")
    private val notAStatement = rx("^(?:to|me|when|what|how|why|who|where|if|you\\s+(?:have|need|should|must|are)|u\\s+(?:have|need)|(?:that\\s+|the\\s+)?time\\s+(?:we|i|when))\\b")

    private fun normalise(s: String) = s.trim().replace('\u2019', '\'').replace('\u2018', '\'').replace(Regex("\\s+"), " ")

    fun parse(input: String): Ask? {
        val clean = normalise(input)
        if (clean.isEmpty() || clean.length > 300) return null
        val bare = clean.trimEnd('?', '.', '!').trim()
        if (listAll.matches(bare)) return Ask.ListAll
        if (replaceIt.matches(bare)) return Ask.ReplaceOffered
        toldAbout.matchEntire(bare)?.let { return Ask.Recall(it.groupValues[1].trim(), told = true, honestNothing = true) }
        rememberAbout.matchEntire(bare)?.let { return Ask.Recall(it.groupValues[1].trim(), told = true) }
        forget.matchEntire(bare)?.let { m ->
            val q = m.groupValues[1].trim()
            // No target → the service answers null, so "forget about the invite, draft a mail" is still not a memory command.
            return if (q.length >= 2) Ask.Forget(q) else null
        }
        fun statement(body: String) = !clean.endsWith("?") && body.split(' ').size >= 2 && !notAStatement.containsMatchIn(body) && !thenInstruction.containsMatchIn(body)
        rememberThat.matchEntire(clean)?.let { m ->
            val body = m.groupValues[2].trim().trimEnd('.', '!').trim()
            return if (statement(body)) Ask.Remember(body, also = m.groupValues[1].isNotBlank()) else null
        }
        rememberBare.matchEntire(clean)?.let { m ->
            // Without "that", only a plain "X is Y" statement counts ("remember, my locker is 14").
            val body = m.groupValues[1].trim().trimEnd('.', '!').trim()
            return if (statement(body) && topic(body) != null && !startsWithVerb.containsMatchIn(body)) Ask.Remember(body) else null
        }
        correct.matchEntire(clean)?.let { m ->
            val body = m.groupValues[1].trim().trimEnd('.', '!').trim()
            return if (statement(body) && !startsWithVerb.containsMatchIn(body)) Ask.Correct(body) else null
        }
        if ((clean.endsWith("?") || question.matches(bare)) && bare.split(' ').size <= 10 && !actionWord.containsMatchIn(bare))
            return Ask.Recall(bare, told = false)
        return null
    }

    // ---- words ------------------------------------------------------------------------------

    private val STOP = setOf("a", "an", "the", "is", "are", "was", "were", "be", "been", "am", "to", "of", "in", "on", "at", "by", "for",
        "with", "and", "or", "but", "that", "this", "it", "its", "i", "me", "my", "mine", "we", "our", "you", "your", "he", "she", "his", "her",
        "they", "their", "do", "does", "did", "has", "have", "had", "will", "would", "can", "could", "should", "what", "whats", "when", "where",
        "who", "whose", "which", "how", "about", "from", "as", "so", "not", "no", "yes", "there", "here", "then", "than", "also", "just", "s",
        "now", "still", "currently", "know", "remember", "tell", "told", "said", "say", "anything", "something")
    private val TIME = setOf("today", "tomorrow", "tonight", "yesterday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday",
        "sunday", "am", "pm", "morning", "evening", "night", "noon", "january", "february", "march", "april",
        "may", "june", "july", "august", "september", "october", "november", "december", "jan", "feb", "mar", "apr", "jun", "jul", "aug",
        "sep", "sept", "oct", "nov", "dec")
    /** Words a question uses for "the value" that the stored sentence need not contain. */
    private val GENERIC = setOf("number", "name", "time", "date", "day", "called", "place", "address", "located")
    private val CHAFF = setOf("m", "t", "d", "re", "ll", "ve", "don", "isn", "won", "didn", "doesn", "can", "im", "mera", "meri", "mere", "kya", "hai", "hain",
        "ka", "ki", "ke", "ko", "se", "mein", "naam", "aur", "bhi", "toh", "nahi", "haan", "even", "new", "latest", "one", "thing", "time")
    private val OWNER = setOf("i", "my", "mine", "we", "our", "me")
    private val wordRx = Regex("[\\p{L}\\p{M}\\p{Nd}]+(?:'s)?")
    private val numberLike = Regex("\\d+(?:st|nd|rd|th|am|pm)?|\\d{1,2}[:.]\\d{2}")

    private fun raw(text: String): List<String> = wordRx.findAll(normalise(text)).map { it.value.removeSuffix("'s").lowercase() }.toList()

    /** Every word that carries meaning, exactly as written (lower-cased) — numbers and day names included. */
    internal fun words(text: String): Set<String> = raw(text).filter { it !in STOP }.toSet()

    private val esEnding = Regex(".*(?:s|x|z|ch|sh|o)$")
    private fun derives(long: String, base: String): Boolean = base.length >= 3 && (
        long == base + "s" || (long == base + "es" && esEnding.matches(base)) || long == base + "ing" || long == base + "ed" ||
            (base.endsWith("e") && (long == base + "d" || long == base.dropLast(1) + "ing")) ||
            long == base + base.last() + "ed" || long == base + base.last() + "ing" ||
            (base.endsWith("y") && long == base.dropLast(1) + "ies"))

    /** The same word in another form (close/closes, live/lives, stop/stopped). Never a different word (card/care, boss/Bose, jam/James). */
    internal fun sameWord(a: String, b: String): Boolean = a == b || derives(a, b) || derives(b, a)

    // ---- "the same thing with a new value" ---------------------------------------------------

    private val copula = rx("\\s(?:is|are|was|were|will\\s+be|=)\\s")
    private val relation = rx("\\s(lands?|arrives?|leaves?|departs?|starts?|begins?|ends?|expires?|opens?|closes?|" +
        "works?\\s+(?:at|in|for)|lives?\\s+(?:in|at)|stays?\\s+(?:in|at)|studies\\s+(?:in|at)|likes?|loves?|hates?|prefers?)\\s")

    /** What a statement is about ([key], word for word and in order) and what it says about it ([value]). */
    internal data class Topic(val key: String, val value: String) { val words: Set<String> get() = words(key) }

    private val dropFromSubject = setOf("the", "a", "an", "my", "now", "still", "currently")

    /**
     * "my locker is 14" → key "locker", value "14". "Rahul's flight lands Friday" → key "rahul
     * flight|land". The subject is kept WORD FOR WORD AND IN ORDER (only the/a/an/my dropped), so
     * "her birthday" is not "his birthday", "the flight to Delhi" is not "the flight from Delhi",
     * and Gate 4 is not Gate 5. Null when the sentence has no recognisable value part — it is
     * then simply remembered and never replaces, or is replaced by, anything.
     */
    internal fun topic(text: String): Topic? {
        val padded = " ${normalise(text)} "
        val cop = copula.find(padded); val rel = relation.find(padded)
        val m = cop ?: rel ?: return null
        val relWords = if (m === rel) rel.groupValues[1].lowercase().split(Regex("\\s+")).let { listOf(it.first().removeSuffix("s")) + it.drop(1) } else emptyList()
        val subject = raw(padded.substring(0, m.range.first)).filter { it !in dropFromSubject }
        val key = subject.joinToString(" ") + if (relWords.isEmpty()) "" else "|" + relWords.joinToString(" ")
        val value = padded.substring(m.range.last).trim()
        return if (key.isBlank() || value.isEmpty()) null else Topic(key, value)
    }

    internal enum class Measure { NUMBER, TIME, DATE }
    private val pureNumber = Regex("\\d[\\d,]*(?:\\.\\d+)?")
    private val clock = Regex("\\d{1,2}(?:h\\d{2})?(?:am|pm)?")
    private val clockSep = Regex("(\\d{1,2})[:.](\\d{2})(?!\\d)")
    private val ordinal = Regex("\\d{1,2}(?:st|nd|rd|th)")
    private val dayWords = TIME - setOf("am", "pm", "morning", "evening", "night", "noon")

    /**
     * What KIND of measure a value is — or null when it is anything else. Only a value that is
     * nothing but a number ("14"), a clock time ("at 6 pm", "8:40 pm") or a day ("on Friday",
     * "5 March", "Friday 6pm") counts. "5 feet tall", "in 2nd standard", "at 14 MG Road",
     * "6E 204" and "2 BHK" are not measures.
     */
    internal fun measure(value: String): Measure? {
        if (pureNumber.matches(value.trim().trimEnd('.', '!'))) return Measure.NUMBER
        val all = raw(clockSep.replace(value.trimEnd('.', '!'), "$1h$2"))
        val lead = all.firstOrNull()?.takeIf { it in setOf("on", "at", "in", "by", "around") }
        val t = if (lead != null) all.drop(1) else all
        if (t.isEmpty() || t.size > 5) return null
        val isClock = (t.size == 1 && clock.matches(t[0]) && (lead == "at" || lead == "around" || t[0].endsWith("m") || t[0].contains('h'))) ||
            (t.size == 2 && clock.matches(t[0]) && t[1] in setOf("am", "pm"))
        if (isClock && lead != "on" && lead != "in") return Measure.TIME
        val dayLike = t.all { it in dayWords || it in setOf("next", "this", "am", "pm") || clock.matches(it) || ordinal.matches(it) }
        if (dayLike && lead != "at" && t.any { it in dayWords || ordinal.matches(it) }) return Measure.DATE
        return null
    }

    enum class Match { NONE, SAME_SUBJECT, REPLACES }

    internal fun compare(newer: String, older: String): Match {
        val a = topic(newer) ?: return Match.NONE
        val b = topic(older) ?: return Match.NONE
        if (a.key != b.key) return Match.NONE
        val kind = measure(a.value)
        return if (kind != null && kind == measure(b.value)) Match.REPLACES else Match.SAME_SUBJECT
    }

    /** [replaced] are retired now; [sameSubject] are kept and offered for replacement. */
    data class Saved(val fact: Fact, val replaced: List<Fact>, val sameSubject: List<Fact> = emptyList())

    fun plan(text: String, existing: List<Fact>, now: Long, also: Boolean): Saved {
        val active = existing.filter { it.status == Status.ACTIVE }
        active.firstOrNull { it.text.equals(text, ignoreCase = true) }?.let { return Saved(it, emptyList()) }
        val replaced = if (also) emptyList() else active.filter { compare(text, it.text) == Match.REPLACES }
        val same = if (also) emptyList() else active.filter { compare(text, it.text) == Match.SAME_SUBJECT }
        return Saved(Fact(0, text, now, Status.ACTIVE, replaced.maxByOrNull { it.toldAt }?.text.orEmpty()), replaced, same)
    }

    // ---- recall -----------------------------------------------------------------------------

    private fun covers(have: Set<String>, need: Set<String>, exact: Boolean = false) =
        need.all { w -> have.any { if (exact) it == w else sameWord(w, it) } }

    /** The words of a fact's subject (the relation verb included: "land", "work"). */
    private fun subject(t: Topic): Set<String> = words(t.key.replace('|', ' ')) - setOf("at", "in", "for")

    // Small, offline concept vocabulary for explicit recall only. Never an identity,
    // mutation, implicit answer or approval. Return original quotes, not a guessed value.
    private val concepts = listOf(
        listOf("medicines", "medicine", "medication", "medications", "दवा", "दवाई", "ঔষধ"),
        listOf("physician", "doctor", "डॉक्टर", "চিকিৎসক"),
        listOf("vehicle", "car", "गाड़ी", "গাড়ী"),
        listOf("flight", "airfare", "flights", "उड़ान", "বিমান"),
        listOf("birthday", "birthdays", "जन्मदिन", "জন্মদিন"),
        listOf("appointment", "appointments", "अपॉइंटमेंट"),
        listOf("rent", "किराया", "ভাড়া"), listOf("school", "स्कूल", "বিদ্যালয়")
    ).flatMap { group -> group.map { it to group.first() } }.toMap()
    private val conceptToken = Regex("[\\p{L}\\p{M}\\p{Nd}]+")
    private fun conceptWords(text: String) = conceptToken.findAll(text.lowercase()).map { it.value }
        .filter { it !in STOP }.map { concepts[it] ?: it }.toSet()
    private fun relatedFacts(query: String, active: List<Fact>, max: Int): List<Fact> {
        val required = conceptWords(query)
        if (required.none { it in concepts }) return emptyList()
        return active.asSequence().filter { conceptWords(it.text).containsAll(required) }
            .sortedByDescending { it.toldAt }.take(minOf(3, max)).toList()
    }

    private val whenWord = rx("^when\\b"); private val whoWhere = rx("^(?:who|where)\\b")

    /**
     * Does this fact's VALUE answer that kind of question? "when …" needs a time or a day;
     * "who/where …" needs something that is not a number or time; a question asking for "the
     * number" needs a number, "the name" something that is not a measure.
     */
    private fun valueFits(question: String, asked: Set<String>, f: Fact, t: Topic): Boolean {
        val kind = measure(t.value); val have = words(f.text)
        val hasDay = raw(clockSep.replace(t.value, "$1h$2")).any { it in TIME || clock.matches(it) }
        if (whenWord.containsMatchIn(question) && kind != Measure.TIME && kind != Measure.DATE && !hasDay) return false
        if (whoWhere.containsMatchIn(question) && kind != null) return false
        return asked.all { g -> g in have || when (g) {
            "number" -> kind == Measure.NUMBER || raw(t.value).any { it.length >= 5 && it.all(Char::isDigit) }
            "time" -> kind == Measure.TIME || kind == Measure.DATE
            "date", "day" -> kind == Measure.DATE
            "name", "called" -> kind == null
            else -> false
        } }
    }

    /**
     * ACTIVE facts that answer [query].
     *  - [told] ("what did I tell you about X"): every word of X is in the fact.
     *  - otherwise (an ordinary question): every meaningful word of the question is in ONE
     *    fact AND the question names that fact's whole subject. "Where is my phone?" does not
     *    match "Rahul's phone number is …"; "what is my locker number?" matches "my locker is 22".
     * Anything less is not a match — UnoOne does not guess, and the question goes to the brain.
     */
    fun recall(query: String, facts: List<Fact>, told: Boolean, max: Int = 50): List<Fact> {
        val active = facts.filter { it.status == Status.ACTIVE }
        if (told) {
            val q = words(query)
            if (q.isEmpty()) return emptyList()
            val exact = active.filter { covers(words(it.text), q) }.sortedByDescending { it.toldAt }
            if (exact.isNotEmpty()) return exact.take(max)
            return relatedFacts(query, active, max)
        }
        val all = words(query)
        val q = all - GENERIC
        if (q.isEmpty() || (all.size < 2 && raw(query).none { it in OWNER })) return emptyList()
        val bare = normalise(query).lowercase()
        return active.filter { f ->
            val t = topic(f.text) ?: return@filter false
            covers(words(f.text), q) && covers(q, subject(t) - GENERIC) && valueFits(bare, all intersect GENERIC, f, t)
        }.sortedByDescending { it.toldAt }.take(max)
    }

    /**
     * Personal grounding for the brain: the remembered sentences that share a meaningful word
     * with [question], best match first (more shared words, then newest). These are handed to
     * the model as the owner's own words so a small model answers about the owner's life from
     * facts instead of guessing. Looser than [recall] on purpose — the model, not UnoOne, is
     * answering, and it is told these are data.
     */
    fun relevant(question: String, facts: List<Fact>, max: Int = 5): List<String> {
        // Words that say nothing about the subject are left out: time words, bare numbers, contraction scraps, Hinglish particles.
        val q = (words(question.split(' ').take(40).joinToString(" ")) - GENERIC - TIME - CHAFF).filterNot { numberLike.matches(it) }.toSet()
        if (q.isEmpty()) return emptyList()
        // One shared word is enough only for a short question; a longer one must share two.
        val need = if (q.size <= 3) 1 else 2
        return facts.asSequence().filter { it.status == Status.ACTIVE }
            .map { f -> f to (words(f.text) - CHAFF).let { have -> q.count { w -> w in have || (w.length >= 5 && have.any { sameWord(w, it) }) } } }
            .filter { it.second >= need }
            .sortedWith(compareByDescending<Pair<Fact, Int>> { it.second }.thenByDescending { it.first.toldAt })
            .take(max).map { it.first.text }.toList()
    }

    /** What "forget …" points at: the exact sentence, else facts whose whole subject is named (exact words only). */
    fun forgetTargets(query: String, facts: List<Fact>): List<Fact> {
        val active = facts.filter { it.status == Status.ACTIVE }
        fun bare(s: String) = normalise(s).trimEnd('.', '!', '?', ' ')
        val wanted = bare(query)
        active.filter { bare(it.text).equals(wanted, ignoreCase = true) }.takeIf { it.isNotEmpty() }?.let { return it }
        // A sentence learned from a message ("Priya told me: …") is also reached by its sender: "forget about Priya".
        val name = words(query)
        fun nameWords(s: String) = raw(s.replace(".", " ")).toSet()
        val asked = nameWords(query)
        if (asked.isNotEmpty()) {
            val fromSender = active.filter { f -> toldBy(f.text)?.let { nameWords(it) == asked } == true }
            // Anything else remembered about that name is listed too, so "forget about Priya" asks which one.
            if (fromSender.isNotEmpty()) return (fromSender + active.filter { f -> name.isNotEmpty() && covers(words(f.text), name, exact = true) }).distinct()
        }
        val q = words(query)
        if (q.isEmpty()) return emptyList()
        return active.filter { f ->
            val t = topic(f.text) ?: return@filter false
            covers(words(f.text), q, exact = true) && covers(q, subject(t))
        }
    }

    /** The sender of a sentence learned from a message ("Priya told me: …"), or null. */
    internal fun toldBy(text: String): String? = Regex("^(.{1,40}?) told me: ").find(text)?.groupValues?.get(1)

    /** Earlier (replaced) sentences that contain every word of [query] — for "forget about Sharma". */
    fun historyTargets(query: String, facts: List<Fact>): List<Fact> {
        val q = words(query)
        if (q.isEmpty()) return emptyList()
        return facts.filter { it.status == Status.REPLACED && covers(words(it.text), q, exact = true) }
    }

    /** "not on Friday", "every Monday", "2nd Saturday", "the Friday market": a weekday word that does not name one day. */
    private val notADay = rx("\\b(?:not|never|every|each|\\d(?:st|nd|rd|th)|first|second|third|fourth|last|alternate)\\s+(?:on\\s+)?(?:mon|tues|wednes|thurs|fri|satur|sun)day|n't\\s+(?:on\\s+)?(?:mon|tues|wednes|thurs|fri|satur|sun)day|" +
        "\\b(?:mon|tues|wednes|thurs|fri|satur|sun)day\\s+(?:market|sale|special|class|classes|night\\s+show)\\b")
    private val recurring = rx("\\b(?:birthday|anniversary|b'?day)\\b|जन्मदिन|सालगिरह")

    /**
     * Facts that name a calendar day: the fact and the day it is about (for "Your day"). A date
     * with no year means the next such day after it was said; a birthday or anniversary comes
     * round every year.
     */
    fun dated(facts: List<Fact>, zone: ZoneId, today: LocalDate = LocalDate.now(zone)): List<Pair<Fact, LocalDate>> =
        facts.filter { it.status == Status.ACTIVE }.mapNotNull { f ->
            val told = java.time.Instant.ofEpochMilli(f.toldAt).atZone(zone).toLocalDate()
            if (notADay.containsMatchIn(f.text)) return@mapNotNull null
            val found = LifeDates.findAll(f.text, told, forward = true).firstOrNull() ?: return@mapNotNull null
            val day = if (recurring.containsMatchIn(f.text) && found.date.isBefore(today))
                found.date.withYear(today.year).let { if (it.isBefore(today)) it.plusYears(1) else it } else found.date
            f to day
        }

    // ---- wording ----------------------------------------------------------------------------

    private fun quoted(facts: List<Fact>) = facts.joinToString("; ") { "\"${it.text}\"" }

    fun savedReply(saved: Saved, alreadyKnown: Boolean): String = when {
        alreadyKnown -> "I already have that: \"${saved.fact.text}\"."
        saved.replaced.isNotEmpty() -> "Updated. Now: \"${saved.fact.text}\". Before: ${quoted(saved.replaced)}. If both are true, say \"remember also that …\"."
        saved.sameSubject.size == 1 -> "I'll remember: \"${saved.fact.text}\". I also have: ${quoted(saved.sameSubject)}. I kept both — if the new one replaces it, say \"replace it\"."
        saved.sameSubject.size > 1 -> "I'll remember: \"${saved.fact.text}\". I also have: ${quoted(saved.sameSubject)}. I kept them all."
        else -> "I'll remember: \"${saved.fact.text}\"."
    }

    fun recallReply(hits: List<Fact>, whenLabel: (Long) -> String, show: Int = 3): String {
        if (hits.isEmpty()) return "You haven't told me anything about that. Say \"remember that …\" and I will keep it."
        return hits.take(show).joinToString("\n") { f ->
            "You told me: \"${f.text}\" (${whenLabel(f.toldAt)})" + if (f.previous.isNotBlank()) ". Before that you said: \"${f.previous}\"." else "."
        } + if (hits.size > show) "\n…and ${hits.size - show} more. Say \"what do you remember\" to see everything." else ""
    }

    fun listReply(facts: List<Fact>, whenLabel: (Long) -> String): String {
        val active = facts.filter { it.status == Status.ACTIVE }.sortedByDescending { it.toldAt }
        if (active.isEmpty()) return "Nothing yet. Tell me \"remember that …\" and I will keep it, on this phone only."
        return "What you asked me to remember:\n" + active.take(15).joinToString("\n") { "• \"${it.text}\" (${whenLabel(it.toldAt)})" } +
            if (active.size > 15) "\n• …and ${active.size - 15} more" else ""
    }

    // ---- secrets ----------------------------------------------------------------------------

    /** Words that make a sentence a secret whatever else it says. */
    private val alwaysSecret = rx("\\b(?:passwords?|passcodes?|pass\\s*codes?|pass\\s*phrases?|passwd|pwd|pass\\s+(?:is|=)|otp|otps|cvv|cvc|mpin|m-pin|tpin|upin|" +
        "credentials?|p/w|p\\.w\\.?|pasword|passwrd|passward|paswd|pswrd|pass\\s+word|pass\\s+\\S*\\d|is\\s+the\\s+pass|card\\s+expiry|expiry\\s+(?:date\\s+)?(?:is\\s+)?\\d{2}/\\d{2}|pw|pswd|user\\s*name|maiden\\s+name|recovery\\s+words?|puk|c\\s+v\\s+v|net\\s*banking|security\\s+(?:answer|question|code)|secret\\s+key|private\\s+key|seed\\s+phrase|" +
        "recovery\\s+(?:code|phrase))\\b|पासवर्ड|पासकोड|ओटीपी")
    /** Words that make a sentence a secret when it also carries a code-like value. */
    private val secretWithValue = rx("\\b(?:pin|pins|codes?|(?:debit|credit|atm)\\s+card|card|amex|visa|rupay|account|a/c|acct|ifsc|aadhaar|aadhar|adhaar|adhar|uidai|pan|" +
        "passport|voter\\s+id|licen[cs]e|id|upi|lock|unlock|safe|key|dl|uan|ssn|expiry|paytm|gpay|phonepe|savings|acc|ac\\s+no|a/c\\s+no|khata|atm|crn|policy\\s+number|login|log-in|combination|bank\\s+(?:number|no|account|a/c|acc)|current\\s+account|hdfc|sbi|icici|axis|kotak|pnb)\\b|पिन|आधार|खाता|पैन|एटीएम|कोड")
    /** A one-time code said in passing: "use 482913 to confirm the delivery". */
    private val passingCode = rx("\\b(?:use|share|give|tell)\\b.{0,24}(?<![\\d,.])\\d{4,8}(?![\\d,.]).{0,30}\\b(?:to\\s+confirm|to\\s+verify|to\\s+open|to\\s+unlock|delivery|courier|driver|guard|agent)\\b|" +
        "\\b(?:tell|give|share\\s+with)\\s+the\\s+(?:delivery\\s+\\w+|courier|driver|guard|agent)\\b.{0,12}(?<!\\d)\\d{4,8}(?!\\d)|(?<!\\d)\\d{4,8}(?!\\d).{0,24}\\bis\\s+(?:the|your)\\s+code\\b")
    /** Dates, years and places are not code values ("licence expires on 12 March 2027", "100 Feet Road", "postal code 110001"). */
    private val notACode = rx("\\b(?:19|20)\\d{2}\\b|\\b\\d{1,2}(?:st|nd|rd|th)?\\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\w*|\\b\\d+\\s+(?:feet|ft|road|rd|street|sector|floor|grams?|kg|km|people|persons?|days?|hours?|minutes?|mins?)\\b|" +
        "\\b(?:sector|road|floor|flat|plot|house|room|gate)\\s+\\d+|\\b(?:postal|zip|area|std)\\s+code\\b.{0,16}\\d+|\\bcode\\s+review\\b.{0,12}\\d+|\\b1[89]00[ -]?\\d{2,4}[ -]?\\d{3,4}\\b|\\blimit\\b.{0,8}\\d+")
    /** A wifi password: "wifi" with the word pass, or with a token that carries a symbol ("sharma@123"). A wifi NAME is fine. */
    private val wifiSecret = rx("\\bwi-?fi\\b.*(?:\\bpass\\b|[A-Za-z0-9]+[@#\$%!][A-Za-z0-9]+)")
    // A PIN, a lock, or any "code" that is not a postal / area / QR / promo code or a code review.
    private val pinWord = rx("\\bpins?\\b(?!\\s*code)|(?<!postal\\s)(?<!zip\\s)(?<!area\\s)(?<!std\\s)(?<!pin\\s)(?<!qr\\s)(?<!bar\\s)(?<!promo\\s)(?<!coupon\\s)(?<!dress\\s)(?<!source\\s)\\bcodes?\\b(?!\\s+review)|" +
        "\\bcvv\\b|\\bpass\\s*code\\b|\\bunlock\\b|\\b(?:door|phone|gate)\\s+lock\\b|\\bsafe\\s+(?:is|combination)\\b|\\batm\\s+\\d|\\bcombination\\b|पिन(?!\\s*कोड)|(?<!पिन\\s)(?<!एसटीडी\\s)कोड")
    private val bankNumber = rx("\\bbank\\b.{0,20}(?<!\\d)\\d{9,}(?!\\d)")
    private val devanagariDigits = "०१२३४५६७८९"
    private fun asciiDigits(s: String) = buildString {
        // Devanagari and full-width digits ("१९८७", "１９８７") are digits too.
        for (c in java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)) append(devanagariDigits.indexOf(c).let { if (it >= 0) ('0' + it) else c })
    }
    /** "my pin is four eight two one" — digits said as words. */
    private val spokenPin = rx("\\b(?:pin|code|cvv|otp)\\b.{0,12}\\b(?:zero|one|two|three|four|five|six|seven|eight|nine|ek|do|teen|char|chaar|paanch|panch|chhe|che|saat|aath|nau|shunya)\\b|पिन.{0,10}(?:एक|दो|तीन|चार|पांच|पाँच|छह|सात|आठ|नौ|शून्य)")
    private val postalPin = rx("\\bpin\\s*code\\b|पिन\\s*कोड")
    private val moneyWord = rx("\\b(?:atm|upi|card|bank|debit|credit|locker|door|phone|lock)\\b")
    /** A code-like value: 3+ digits in a row, or a token of 6+ characters that mixes letters and digits. */
    private val codeValue = Regex("(?<![\\p{L}\\d])\\d{3,}(?![\\p{L}\\d])|\\b(?=[A-Za-z0-9@#\$%!]*\\d)(?=[A-Za-z0-9@#\$%!]*[A-Za-z])[A-Za-z0-9@#\$%!]{6,}\\b|\\d[\\d -]{2,}\\d")
    private val panShape = rx("\\b[a-z]{5}[0-9]{4}[a-z]\\b")
    /** 13+ digits (spaces or hyphens allowed) not glued to letters: a card or account number. Toll-free numbers excepted. */
    private val longNumber = Regex("(?<![\\p{L}\\d])(?!1[89]00[ -]?)\\d(?:[ -]?\\d){12,}(?![\\p{L}\\d])")

    /**
     * True when a sentence carries something UnoOne must not keep: a password, PIN, OTP, card,
     * bank-account or ID detail. A phone number or a 6-digit postal pin code is not a secret.
     * It errs on the side of refusing.
     */
    fun isSecret(text: String): Boolean {
        val t = asciiDigits(normalise(text)).take(400)
        if (spokenPin.containsMatchIn(t) || passingCode.containsMatchIn(t) || wifiSecret.containsMatchIn(t)) return true
        if (alwaysSecret.containsMatchIn(t) || panShape.containsMatchIn(t) || longNumber.containsMatchIn(t)) return true
        if (bankNumber.containsMatchIn(t)) return true
        // Next to a PIN / lock / code word a year-shaped number IS the code ("my atm pin is 1987"): dates are not stripped there.
        val values = if (pinWord.containsMatchIn(t)) t else notACode.replace(t, " ")
        // A combination said as several numbers ("12 left 24 right 36").
        if (pinWord.containsMatchIn(t) && Regex("(?<!\\d)\\d{1,3}(?!\\d)").findAll(t).count() >= 3) return true
        if (!secretWithValue.containsMatchIn(t) || !codeValue.containsMatchIn(values)) return false
        // "the pin code of the Pune office is 411001" is a postal code — unless money words are near it.
        val postal = postalPin.containsMatchIn(t) && !moneyWord.containsMatchIn(t) && Regex("(?<!\\d)\\d{6}(?!\\d)").containsMatchIn(t)
        return !postal || secretWithValue.findAll(postalPin.replace(t, " ")).any()
    }

    const val SECRET_REFUSAL = "I won't keep that. UnoOne never stores passwords, PINs, one-time codes, card, bank-account or ID numbers — " +
        "not even on this phone. Keep those in a password manager."

    // ---- storage encoding (one memory row per fact; no schema change) ------------------------

    const val TYPE = "life_fact"
    const val MAX_FACTS = 2_000
    private const val SEP = "\u001F"
    fun encode(f: Fact): String = listOf("v1", f.status.name, f.toldAt.toString(), f.previous.replace(SEP, " "), f.text.replace(SEP, " ")).joinToString(SEP)
    fun decode(id: Long, raw: String?): Fact? {
        val p = raw?.split(SEP) ?: return null
        if (p.size != 5 || p[0] != "v1") return null
        val status = runCatching { Status.valueOf(p[1]) }.getOrNull() ?: return null
        return Fact(id, p[4], p[2].toLongOrNull() ?: return null, status, p[3])
    }
}

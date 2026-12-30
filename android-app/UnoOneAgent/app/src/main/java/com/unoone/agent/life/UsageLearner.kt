package com.unoone.agent.life

import com.unoone.agent.storage.dao.MemoryDao
import com.unoone.agent.storage.entity.MemoryEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Learning from USE: every time the brain plans a request and the action then really
 * succeeds, UnoOne keeps the pair — what the owner said, and what was done. The next time
 * the owner says something similar, the closest pairs are handed to the brain as worked
 * examples from this owner's own history ("few-shot from your own use").
 *
 * This is how a small model gets better the more the phone is used, with no training and
 * with any model: the knowledge is kept by UnoOne and travels with the owner, not with the
 * model. It only ever SUGGESTS to the planner; every action still passes the same safety
 * checks and confirmations as before. Requests handled by fixed rules are not recorded (they
 * never needed the brain), and nothing that looks like a secret is kept.
 * Pure rules + one small store. JVM-tested.
 */
object UsageLearner {
    data class Example(val id: Long, val command: String, val tool: String, val args: String, val count: Int, val lastAt: Long)

    const val TYPE = "usage_example"
    const val MAX_EXAMPLES = 400
    private const val SEP = "\u001F"

    fun encode(e: Example): String = listOf("u1", e.count.toString(), e.lastAt.toString(), e.tool, e.args.replace(SEP, " "), e.command.replace(SEP, " ")).joinToString(SEP)
    fun decode(id: Long, raw: String?): Example? {
        val p = raw?.split(SEP) ?: return null
        if (p.size != 6 || p[0] != "u1") return null
        return Example(id, p[5], p[3], p[4], p[1].toIntOrNull() ?: return null, p[2].toLongOrNull() ?: return null)
    }

    /** One line, no control characters, no double quotes: a stored pair can never forge a second line in the planner's prompt. */
    internal fun tidy(s: String): String = s.replace(Regex("[\\p{Cntrl}\\u0085\\u2028\\u2029\\u202A-\\u202E]+"), " ").replace('"', '\'').replace(Regex("\\s+"), " ").trim()

    private fun normal(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ").trimEnd('.', '!', '?')

    /** Worth keeping: a short, ordinary request, a named tool, and nothing secret. */
    fun keepable(command: String, tool: String, args: String): Boolean =
        tool.isNotBlank() && tool != "speak_response" && command.trim().length in 4..160 && args.length <= 400 &&
            !LivingMemory.isSecret(command) && !LivingMemory.isSecret(args) && !LivingMemory.isSecret("$command $args") && !looksLikeValue.containsMatchIn(args) &&
            !bareCode.containsMatchIn(command) && !bareCode.containsMatchIn(args) && !typedValue.containsMatchIn(command)
    /** A password-like token or a bare 4+ digit number in the arguments: never kept, whatever the words around it. */
    private val looksLikeValue = Regex("(?<![\\p{L}\\d:/.-])\\d{4,}(?![\\p{L}\\d:/.-])|\\b(?=[A-Za-z0-9@#\$%!_]*\\d)(?=[A-Za-z0-9@#\$%!_]*[A-Za-z])(?=[A-Za-z0-9@#\$%!_]*[@#\$%!_])[A-Za-z0-9@#\$%!_]{6,}")
    private val bareCode = Regex("(?<![\\p{L}\\d:/.-])\\d{4,}(?![\\p{L}\\d:/.-])")
    /** "type hunter2 in the box", "enter sunshine2024": what is typed is a value, never kept. */
    private val typedValue = Regex("(?i)\\b(?:type|enter|unlock\\s+with|input)\\s+\\S*\\d\\S*")
    private val polarity = setOf("on", "off", "not", "don't", "dont", "never", "no", "all", "delete", "remove", "stop", "cancel", "am", "pm",
        "enable", "disable", "start", "open", "close", "lock", "unlock", "mute", "unmute", "increase", "decrease", "up", "down", "add", "play", "pause",
        "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
        "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "hundred", "half", "quarter",
        "ek", "do", "teen", "char", "chaar", "paanch", "panch", "chhe", "che", "saat", "aath", "nau", "das", "gyarah", "barah",
        "morning", "evening", "night", "today", "tomorrow")
    private val toWhom = setOf("to", "message", "call", "ping", "text", "email", "mail", "tell", "ring", "whatsapp", "remind", "ask", "send", "dial", "share", "with", "for", "let", "invite", "pay")
    private val articles = setOf("the", "my", "a", "an")
    /** Who the request is addressed to: the word after to / message / call / tell… — it must be the same person, capitalised or not. */
    private fun recipients(s: String): Set<String> = tokens(s).map { it.lowercase() }.let { t ->
        t.indices.filter { t[it] in toWhom }.mapNotNull { i -> t.drop(i + 1).firstOrNull { it !in articles } }.toSet()
    }
    private val wordRx = Regex("[\\p{L}\\p{Nd}']+")
    private fun tokens(s: String) = wordRx.findAll(s).map { it.value }.toList()
    /** Names (capitalised words after the first), numbers and on/off/not words: these must be THE SAME for an example to apply. */
    private fun anchors(s: String): Set<String> = tokens(s).let { t ->
        (t.drop(1).filter { it.first().isUpperCase() && it.length > 1 && it != "I" && !it.startsWith("I'") } + t.filter { it.any(Char::isDigit) } + t.filter { it.lowercase() in polarity })
            .map { it.lowercase() }.toSet()
    }

    /** The same request done the same way again strengthens the pair instead of duplicating it. */
    fun sameAs(e: Example, command: String, tool: String): Boolean = e.tool == tool && normal(e.command) == normal(command)

    /**
     * The past requests most like [command]: at least half of its meaningful words are shared
     * (and at least two, unless it only has one). Best overlap first, then most used, then newest.
     */
    fun relevant(command: String, examples: List<Example>, max: Int = 3): List<Example> {
        val q = LivingMemory.words(command.take(300))
        if (q.size < 2) return emptyList()
        val need = maxOf(2, (q.size + 1) / 2)
        val mine = anchors(command.take(300))
        // "message Boss" never borrows "message Mom"; "turn on" never borrows "turn off"; 6 pm never borrows 6 am.
        val whom = recipients(command.take(300))
        return examples.asSequence().filter { anchors(it.command) == mine && recipients(it.command) == whom }
            .map { e -> e to LivingMemory.words(e.command).let { have -> q.count { w -> have.any { LivingMemory.sameWord(w, it) } } } }
            .filter { it.second >= need }
            .sortedWith(compareByDescending<Pair<Example, Int>> { it.second }.thenByDescending { it.first.count }.thenByDescending { it.first.lastAt })
            .take(max).map { it.first }.toList()
    }

    private val clearAsk = Regex("(?i)^(?:please\\s+)?forget\\s+(?:how\\s+i\\s+use\\s+you|what\\s+you\\s+(?:have\\s+)?learn(?:ed|t)\\s+from\\s+(?:my\\s+use|how\\s+i\\s+use\\s+you))$")
    /** "forget how I use you": the owner's switch to wipe everything learned from use. */
    fun isClearAsk(input: String): Boolean = clearAsk.matches(input.trim().trimEnd('.', '!').replace(Regex("\\s+"), " "))
    fun clearedReply(n: Int): String = if (n == 0) "I had not learned anything from how you use me yet."
        else "Forgotten. I deleted the $n example${if (n == 1) "" else "s"} I had learned from how you use me. I will start learning again from now."

    /** One line per example, as it is shown to the planner. */
    fun promptLine(e: Example): String = "\"${tidy(e.command).take(120)}\" was done with ${tidy(e.tool)} ${tidy(e.args).take(160)}".trim()
}

/** The store behind [UsageLearner]: rows in the existing memories table (type "usage_example"); no schema change. */
class UsageLearnerService(private val dao: MemoryDao) {
    private val lock = Mutex()

    @Volatile private var cached: List<Pair<MemoryEntity, UsageLearner.Example>>? = null   // this service is the only writer of these rows
    private suspend fun load(): List<Pair<MemoryEntity, UsageLearner.Example>> = cached
        ?: dao.getByTypeList(UsageLearner.TYPE).mapNotNull { row -> UsageLearner.decode(row.id, row.value)?.let { row to it } }.also { cached = it }

    suspend fun examples(): List<UsageLearner.Example> = load().map { it.second }

    /** Called only after a brain-planned action really succeeded. */
    suspend fun record(command: String, tool: String, args: String, now: Long = System.currentTimeMillis()) = lock.withLock {
        try { recordLocked(command, tool, args, now) } finally { cached = null }
    }

    private suspend fun recordLocked(command: String, tool: String, args: String, now: Long) {
        val command = UsageLearner.tidy(command); val tool = UsageLearner.tidy(tool).replace(" ", "_"); val args = UsageLearner.tidy(args)
        if (!UsageLearner.keepable(command, tool, args)) return
        val rows = load()
        val same = rows.firstOrNull { UsageLearner.sameAs(it.second, command, tool) }
        if (same != null) {
            dao.update(same.first.copy(value = UsageLearner.encode(same.second.copy(args = args, count = same.second.count + 1, lastAt = now)), updatedAt = now))
            return
        }
        // Bounded: the least used, oldest pair makes room.
        if (rows.size >= UsageLearner.MAX_EXAMPLES) rows.minWithOrNull(compareBy({ it.second.count }, { it.second.lastAt }))?.let { dao.delete(it.first) }
        dao.insert(MemoryEntity(key = "usage:" + java.util.UUID.randomUUID(), value = UsageLearner.encode(UsageLearner.Example(0, command.trim(), tool, args, 1, now)),
            type = UsageLearner.TYPE, createdAt = now, updatedAt = now))
        android.util.Log.i("UnoOneLearn", "usage example kept: tool=$tool total=${rows.size + 1}")
    }

    suspend fun linesFor(command: String): List<String> =
        attempt { UsageLearner.relevant(command, examples()).map(UsageLearner::promptLine) }.getOrDefault(emptyList())

    /** "forget how I use you": wipes every learned pair. Returns how many were removed. */
    suspend fun clear(): Int = lock.withLock { try { load().onEach { dao.delete(it.first) }.size } finally { cached = null } }
}

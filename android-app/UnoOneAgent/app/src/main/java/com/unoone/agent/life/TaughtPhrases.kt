package com.unoone.agent.life

import com.unoone.agent.storage.dao.MemoryDao
import com.unoone.agent.storage.entity.MemoryEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Teach it once, in words: "when I say heading home, message Mom I'm leaving". From then on
 * saying "heading home" does exactly that — through the SAME pipeline as if the owner had
 * said the full command, so every safety check and confirmation still applies. No model is
 * involved in recognising a taught phrase, so it works identically with any brain or none.
 *
 * Strict by design: the phrase must be said on its own, word for word; a phrase that already
 * means something to UnoOne cannot be taught over; a taught command is expanded once, never
 * recursively; nothing secret is stored. Pure rules + a small store. JVM-tested.
 */
object TaughtPhrases {
    data class Taught(val id: Long, val phrase: String, val command: String, val taughtAt: Long)

    sealed interface Ask {
        /** [said] is the phrase as the owner wrote it (apostrophes kept), for the "already means something" check. */
        data class Teach(val phrase: String, val command: String, val said: String = phrase) : Ask
        data class Forget(val phrase: String) : Ask
        data object ListAll : Ask
    }

    const val TYPE = "taught_phrase"
    const val MAX = 100
    private const val SEP = "\u001F"
    fun encode(t: Taught): String = listOf("t1", t.taughtAt.toString(), t.phrase.replace(SEP, " "), t.command.replace(SEP, " ")).joinToString(SEP)
    fun decode(id: Long, raw: String?): Taught? {
        val p = raw?.split(SEP) ?: return null
        if (p.size != 4 || p[0] != "t1") return null
        return Taught(id, p[2], p[3], p[1].toLongOrNull() ?: return null)
    }

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val teach = rx("^(?:when|whenever|if)\\s+i\\s+say\\s+[\"'“]?(.+?)[\"'”]?\\s*(?:,|\\bthen\\b|\\bmeans\\b|\\bit\\s+means\\b|\\byou\\s+should\\b|\\bdo\\s+this\\s*:)\\s*(.+)$")
    private val teachHindi = rx("^jab\\s+(?:main|mai|me)\\s+[\"'“]?(.+?)[\"'”]?\\s+(?:bolun|bolu|kahun|kahu)\\s*(?:,|\\bto\\b|\\btoh\\b)\\s*(.+)$")
    private val forget = rx("^(?:forget|remove|delete|unlearn)\\s+(?:the\\s+)?(?:phrase|shortcut)\\s+[\"'“]?(.+?)[\"'”]?$|^forget\\s+what\\s+[\"'“]?(.+?)[\"'”]?\\s+means$")
    private val list = rx("^(?:what\\s+(?:have\\s+i|did\\s+i)\\s+(?:taught|teach)\\s+you|(?:show|list)\\s+(?:me\\s+)?(?:my\\s+)?(?:taught\\s+)?(?:phrases|shortcuts)|my\\s+(?:phrases|shortcuts))$")

    private val notACommand = rx("^(?:you|i|i'm|i'll|we|he|she|they|it|it's|the|my|your|will|would|tum|main|mai|aap|woh|that|this|there|do\\s+it|say\\s+it|don'?t|just|never|always)\\b|\\?")
    /** Words that already carry meaning in a conversation with UnoOne: never taught over, alone or as a whole phrase. */
    private val RESERVED = setOf("yes", "no", "ok", "okay", "stop", "cancel", "cancel that", "confirm", "skip", "never mind", "nevermind", "replace it", "remember all",
        "listen", "listen to me", "uno", "uno one", "hello", "hi", "hey", "thanks", "thank you", "sorry", "please", "go ahead", "do it", "yes please", "no thanks",
        "haan", "nahi", "theek hai", "send", "send it", "delete", "undo", "back", "home", "help", "what", "why", "bye")

    /** A 4–8 digit number (a code; a phone number is longer) or a value to be typed/entered: never stored in a phrase. */
    private val shortCode = Regex("(?<![\\d:/.-])\\d{4,8}(?![\\d:/.-])")
    private val typedValue = Regex("(?i)\\b(?:type|enter|input|unlock\\s+with|connect\\s+using|log\\s*in\\s+with)\\s+\\S*\\d\\S*")

    /** A phrase may not begin with a word that answers or controls UnoOne. */
    private val RESERVED_START = setOf("stop", "cancel", "confirm", "yes", "no", "skip", "remember", "forget", "voice", "do", "sure", "all", "what", "when", "why", "how", "who", "where")

    fun key(s: String): String = s.trim().replace('\u2019', '\'').lowercase().trimEnd('.', '!', '?').replace(Regex("[\"'“”,]"), "").replace(Regex("\\s+"), " ").trim()

    fun parse(input: String): Ask? {
        val clean = input.trim().replace('\u2019', '\'').replace(Regex("\\s+"), " ")
        if (clean.isEmpty() || clean.length > 300 || clean.endsWith("?")) return null
        val bare = clean.trimEnd('.', '!')
        if (list.matches(bare)) return Ask.ListAll
        forget.matchEntire(bare)?.let { m -> return Ask.Forget(key(m.groupValues[1].ifBlank { m.groupValues[2] })) }
        (teach.matchEntire(bare) ?: teachHindi.matchEntire(bare))?.let { m ->
            val phrase = key(m.groupValues[1]); val command = m.groupValues[2].trim().removePrefix("please ").trim()
            // An ordinary remark ("when I say jump, you say how high", "if I say so myself, the food was great") is not a lesson:
            // the command must read like an instruction, not start with a pronoun or article, and not be a question.
            return if (phrase.isNotEmpty() && command.length >= 4 && !notACommand.containsMatchIn(command)) Ask.Teach(phrase, command, m.groupValues[1].trim()) else null
        }
        return null
    }

    /** Why a phrase/command pair cannot be taught, or null when it can. [meansSomething] = UnoOne already understands the phrase. */
    fun refusal(phrase: String, command: String, meansSomething: Boolean, count: Int): String? = when {
        phrase.split(' ').size > 6 -> "A phrase can be at most six words. Try a shorter one."
        phrase.split(' ').size < 2 -> "A phrase needs at least two words, so an ordinary word can never set it off by accident. Try \"$phrase time\" or similar."
        phrase in RESERVED || phrase.split(' ').all { it in RESERVED } || phrase.split(' ').first() in RESERVED_START -> "\"$phrase\" already means something in our conversations, so I won't change it. Pick a different phrase."
        meansSomething -> "\"$phrase\" already means something to me, so I won't change it. Pick a different phrase."
        (" " + key(command) + " ").contains(" $phrase ") -> "The command contains the phrase itself, which would loop. Say the full command without \"$phrase\"."
        LivingMemory.isSecret(command) || LivingMemory.isSecret(phrase) || LivingMemory.isSecret("$phrase: $command") ||
            shortCode.containsMatchIn(command) || typedValue.containsMatchIn(command) -> LivingMemory.SECRET_REFUSAL
        count >= MAX -> "I already hold $MAX taught phrases. Say \"forget the phrase …\" for one, then teach me again."
        else -> null
    }

    /** The taught command for something said — only when the whole sentence is the phrase. */
    fun expand(input: String, taught: List<Taught>): Taught? = key(input).let { said -> taught.firstOrNull { it.phrase == said } }
}

/** The store behind [TaughtPhrases]: rows in the existing memories table (type "taught_phrase"); no schema change. */
class TaughtPhraseService(
    private val dao: MemoryDao,
    private val onChanged: suspend (rowId: Long) -> Unit = {},
    private val onDeleted: suspend (row: MemoryEntity) -> Unit = {},
    private val meansSomething: suspend (String) -> Boolean,
) {
    // Vault backup: every write is reported so the encrypted vault mirrors it. A hook failure never fails the request.
    private suspend fun ins(e: MemoryEntity): Long = dao.insert(e).also { id -> attempt { onChanged(id) } }
    private suspend fun upd(e: MemoryEntity) { dao.update(e); attempt { onChanged(e.id) } }
    private suspend fun del(e: MemoryEntity) { dao.delete(e); attempt { onDeleted(e) } }

    private val lock = Mutex()
    private suspend fun rows() = dao.getByTypeList(TaughtPhrases.TYPE).mapNotNull { r -> TaughtPhrases.decode(r.id, r.value)?.let { r to it } }
    suspend fun all(): List<TaughtPhrases.Taught> = rows().map { it.second }

    /** The full command when [input] is exactly a taught phrase, else null. */
    suspend fun expand(input: String): TaughtPhrases.Taught? =
        if (input.length > 80) null else attempt { TaughtPhrases.expand(input, all()) }.getOrNull()

    /** The reply for a teach / forget / list sentence, or null when the sentence is not for this lane. */
    suspend fun handle(input: String, now: Long = System.currentTimeMillis()): String? {
        val ask = TaughtPhrases.parse(input) ?: return null
        return lock.withLock {
            val rows = rows()
            when (ask) {
                is TaughtPhrases.Ask.ListAll -> if (rows.isEmpty()) "You haven't taught me any phrases yet. Say: when I say heading home, message Mom I'm leaving."
                    else "Phrases you taught me:\n" + rows.sortedBy { it.second.phrase }.joinToString("\n") { "• \"${it.second.phrase}\" → ${it.second.command}" }
                is TaughtPhrases.Ask.Forget -> rows.firstOrNull { it.second.phrase == ask.phrase }?.let {
                    del(it.first)
                    "Forgotten. \"${ask.phrase}\" no longer does anything special."
                }
                is TaughtPhrases.Ask.Teach -> {
                    val existing = rows.firstOrNull { it.second.phrase == ask.phrase }
                    val known = existing == null && attempt { meansSomething(ask.phrase) || meansSomething(ask.said) }.getOrDefault(true)
                    TaughtPhrases.refusal(ask.phrase, ask.command, known, rows.size - (if (existing != null) 1 else 0))?.let { return@withLock it }
                    val taught = TaughtPhrases.Taught(0, ask.phrase, ask.command, now)
                    if (existing != null) upd(existing.first.copy(value = TaughtPhrases.encode(taught), updatedAt = now))
                    else ins(MemoryEntity(key = "taught:" + java.util.UUID.randomUUID(), value = TaughtPhrases.encode(taught), type = TaughtPhrases.TYPE, createdAt = now, updatedAt = now))
                    (if (existing != null) "Updated. " else "Learned. ") + "When you say \"${ask.phrase}\", I will do: ${ask.command}\n" +
                        "It goes through the same checks as if you had said it in full. To undo: forget the phrase ${ask.phrase}."
                }
            }
        }
    }
}

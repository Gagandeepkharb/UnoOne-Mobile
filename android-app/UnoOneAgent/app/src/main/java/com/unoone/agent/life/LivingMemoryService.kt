package com.unoone.agent.life

import com.unoone.agent.storage.dao.MemoryDao
import com.unoone.agent.storage.entity.MemoryEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import java.util.UUID

/**
 * Stores [LivingMemory] facts in the existing encrypted memories table (one row per fact,
 * type "life_fact") — no schema change. Returns the reply to show/speak, or null when the
 * sentence is not for this lane (the caller then continues with the normal lanes).
 *
 * One request at a time (a mutex), and a replacement writes the NEW sentence before it
 * retires the old one, so an interruption can leave two versions but never none.
 */
class LivingMemoryService(
    private val dao: MemoryDao,
    private val onChanged: suspend (rowId: Long) -> Unit = {},
    private val onDeleted: suspend (row: MemoryEntity) -> Unit = {},
) {
    // Vault backup: every write is reported so the encrypted vault mirrors it. A hook failure never fails the request.
    private suspend fun ins(e: MemoryEntity): Long { cached = null; return dao.insert(e).also { id -> cached = null; attempt { onChanged(id) } } }
    private suspend fun upd(e: MemoryEntity) { cached = null; dao.update(e); cached = null; attempt { onChanged(e.id) } }
    private suspend fun del(e: MemoryEntity) { cached = null; dao.delete(e); cached = null; OnDeviceRecall.clear(); attempt { onDeleted(e) } }

    private val lock = Mutex()

    /** The last "I kept both — say replace it" offer: the new row and the rows it may replace. */
    private data class Offer(val newId: Long, val oldIds: List<Long>, val at: Long)
    @Volatile private var offer: Offer? = null

    // One command can ask for the facts three times (recall, grounding, the brief). They are read once and kept for a
    // short while; every write through this service drops the copy at once.
    @Volatile private var cached: Pair<Long, List<Pair<MemoryEntity, LivingMemory.Fact>>>? = null
    private suspend fun load(): List<Pair<MemoryEntity, LivingMemory.Fact>> {
        cached?.takeIf { System.currentTimeMillis() - it.first in 0..CACHE_MS }?.let { return it.second }
        return dao.getByTypeList(LivingMemory.TYPE).mapNotNull { row -> LivingMemory.decode(row.id, row.value)?.let { row to it } }
            .also { cached = System.currentTimeMillis() to it }
    }

    /** Any other sentence closes the "replace it" offer. */
    fun closeOffer() { offer = null }

    suspend fun facts(): List<LivingMemory.Fact> = load().map { it.second }

    /**
     * @param allowImplicitRecall false when another fixed lane already owns this sentence (a
     *   note search, the clock, an app open…): then an ordinary question is left alone.
     */
    suspend fun handle(input: String, allowImplicitRecall: Boolean = true, now: Long = System.currentTimeMillis(),
                       zone: ZoneId = ZoneId.systemDefault()): String? {
        return lock.withLock {
            val ask = LivingMemory.parse(input)
            // "replace it" answers only the request made JUST before it: anything else in between cancels the offer.
            if (ask == null || (ask is LivingMemory.Ask.Recall && !ask.told && !allowImplicitRecall)) { offer = null; null }
            else answer(ask, now, zone)
        }
    }

    /**
     * Keeps one sentence exactly as given, alongside whatever is already there (nothing is
     * replaced). Used when the owner accepts a suggestion. Returns false for a secret, a
     * duplicate or a full memory.
     */
    enum class Kept { KEPT, ALREADY_HAD, REFUSED, FULL }

    /** [saidAt] is when the sentence was SAID (a message's arrival), so "tomorrow" in it is read from that day. */
    suspend fun keep(text: String, saidAt: Long, now: Long = System.currentTimeMillis()): Kept = lock.withLock {
        val all = load().map { it.second }.filter { it.status == LivingMemory.Status.ACTIVE }
        when {
            LivingMemory.isSecret(text) -> Kept.REFUSED
            all.any { it.text.equals(text, ignoreCase = true) } -> Kept.ALREADY_HAD
            all.size >= LivingMemory.MAX_FACTS -> Kept.FULL
            else -> {
                ins(MemoryEntity(key = "fact:" + UUID.randomUUID(), value = LivingMemory.encode(LivingMemory.Fact(0, text, saidAt)),
                    type = LivingMemory.TYPE, createdAt = now, updatedAt = now))
                Kept.KEPT
            }
        }
    }

    private suspend fun retire(rows: List<Pair<MemoryEntity, LivingMemory.Fact>>, ids: Collection<Long>, now: Long) {
        for ((row, fact) in rows.filter { it.second.id in ids })
            upd(row.copy(value = LivingMemory.encode(fact.copy(status = LivingMemory.Status.REPLACED)), updatedAt = now))
    }

    private suspend fun answer(ask: LivingMemory.Ask, now: Long, zone: ZoneId): String? {
        val rows = load()
        val all = rows.map { it.second }
        val label: (Long) -> String = { DayBrief.whenLabel(it, now, zone) }
        val pending = offer?.takeIf { now - it.at in 0..OFFER_MS }
        if (ask !is LivingMemory.Ask.ReplaceOffered) offer = null
        return when (ask) {
            is LivingMemory.Ask.ListAll -> LivingMemory.listReply(all, label)
            is LivingMemory.Ask.ReplaceOffered -> {
                offer = null
                val fresh = rows.firstOrNull { it.second.id == pending?.newId && it.second.status == LivingMemory.Status.ACTIVE } ?: return null
                val old = rows.filter { it.second.id in pending!!.oldIds && it.second.status == LivingMemory.Status.ACTIVE }
                if (old.isEmpty()) return null
                upd(fresh.first.copy(value = LivingMemory.encode(fresh.second.copy(previous = old.maxBy { it.second.toldAt }.second.text)), updatedAt = now))
                retire(rows, old.map { it.second.id }, now)
                "Replaced. Now: \"${fresh.second.text}\". Before: " + old.joinToString("; ") { "\"${it.second.text}\"" } + "."
            }
            is LivingMemory.Ask.Recall -> {
                val hits = LivingMemory.recall(ask.query, all, ask.told)
                if (ask.told && hits.isEmpty()) {
                    val nearby = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        OnDeviceRecall.related(ask.query, all).take(2)
                    }
                    if (nearby.isNotEmpty()) return "Possible matches from your saved memories, not exact answers:\n" +
                        nearby.joinToString("\n") { "• “${it.text}”" }
                }
                if (hits.isEmpty() && !ask.honestNothing) null else LivingMemory.recallReply(hits, label)
            }
            is LivingMemory.Ask.Forget -> {
                val hits = LivingMemory.forgetTargets(ask.query, all)
                when {
                    hits.size == 1 -> {
                        val gone = hits.single()
                        // Forgetting really deletes: the sentence and every earlier version of it.
                        val key = LivingMemory.topic(gone.text)?.key
                        val history = rows.filter { it.second.status == LivingMemory.Status.REPLACED && key != null && LivingMemory.topic(it.second.text)?.key == key }
                        (history + rows.first { it.second.id == gone.id }).forEach { del(it.first) }
                        "Forgotten and deleted: \"${gone.text}\"."
                    }
                    hits.size > 1 -> "Which one should I forget? Say \"forget that\" followed by the exact sentence:\n" + hits.joinToString("\n") { "• \"${it.text}\"" }
                    else -> {
                        // Nothing current matches. An EARLIER version may ("forget about Sharma"): delete that.
                        val old = LivingMemory.historyTargets(ask.query, all)
                        if (old.isEmpty()) return null       // not a memory command ("forget the alarm")
                        val texts = old.map { it.text }.toSet()
                        rows.filter { it.second.id in old.map { o -> o.id } }.forEach { del(it.first) }
                        rows.filter { it.second.status == LivingMemory.Status.ACTIVE && it.second.previous in texts }
                            .forEach { upd(it.first.copy(value = LivingMemory.encode(it.second.copy(previous = "")), updatedAt = now)) }
                        "Forgotten and deleted the earlier version: " + old.joinToString("; ") { "\"${it.text}\"" } + "."
                    }
                }
            }
            is LivingMemory.Ask.Remember, is LivingMemory.Ask.Correct -> {
                val text = if (ask is LivingMemory.Ask.Remember) ask.text else (ask as LivingMemory.Ask.Correct).text
                val also = (ask as? LivingMemory.Ask.Remember)?.also == true
                val plan = LivingMemory.plan(text, all, now, also)
                // "actually, …" is a memory command ONLY when it changes a number, time or date already remembered.
                if (ask is LivingMemory.Ask.Correct && plan.replaced.isEmpty()) return null
                if (LivingMemory.isSecret(text)) return LivingMemory.SECRET_REFUSAL
                if (plan.fact.id != 0L) return LivingMemory.savedReply(plan, alreadyKnown = true)
                if (all.count { it.status == LivingMemory.Status.ACTIVE } >= LivingMemory.MAX_FACTS)
                    return "My memory is full (${LivingMemory.MAX_FACTS} sentences). Say \"forget that …\" for some, then tell me again."
                val id = ins(MemoryEntity(key = "fact:" + UUID.randomUUID(), value = LivingMemory.encode(plan.fact),
                    type = LivingMemory.TYPE, createdAt = now, updatedAt = now))
                if (plan.replaced.isNotEmpty()) {
                    // Only the most recent earlier version is kept as history; older ones go.
                    val key = LivingMemory.topic(text)?.key
                    rows.filter { it.second.status == LivingMemory.Status.REPLACED && LivingMemory.topic(it.second.text)?.key == key }.forEach { del(it.first) }
                    retire(rows, plan.replaced.map { it.id }, now)
                }
                // The offer exists only when the reply made it: nothing was replaced and exactly one sentence shares the subject.
                if (plan.replaced.isEmpty() && plan.sameSubject.size == 1) offer = Offer(id, plan.sameSubject.map { it.id }, now)
                LivingMemory.savedReply(plan, alreadyKnown = false)
            }
        }
    }

    private companion object { const val OFFER_MS = 2 * 60 * 1000L; const val CACHE_MS = 20_000L }
}

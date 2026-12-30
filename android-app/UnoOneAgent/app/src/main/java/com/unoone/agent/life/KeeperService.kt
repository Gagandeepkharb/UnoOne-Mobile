package com.unoone.agent.life

import android.content.Context
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.notifications.NotificationIntake
import com.unoone.agent.organizer.LocalOrganizer
import com.unoone.agent.organizer.ReminderRecurrence
import com.unoone.agent.organizer.ReminderRuntime
import com.unoone.agent.organizer.ReminderSchedule
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.LocalReminderEntity
import com.unoone.agent.storage.entity.MemoryEntity
import com.unoone.agent.storage.entity.NoteEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * The Keeper at work: saves what [Keeper] read, through the reminder engine and note store that
 * already exist — it adds no second store and changes none of their rules.
 *
 * Timed reminders are ordinary local reminders (exact alarm, same delivery, same screen).
 * Reminders tied to something the phone sees wait as small rows of their own and become an ordinary
 * reminder the moment the thing happens.
 */
class KeeperService(
    context: Context,
    private val db: UnoOneDatabase,
    private val onNoteSaved: suspend (Long) -> Unit = {},
    private val onMemoryChanged: suspend (Long) -> Unit = {},
    private val onMemoryDeleted: suspend (MemoryEntity) -> Unit = {},
    private val accessGranted: () -> Boolean = { NotificationIntake.isGranted(context.applicationContext) },
    private val show: () -> Keeper.Show = {
        val app = context.applicationContext
        when {
            !com.unoone.agent.core.runtime.AgentRuntimeGate.isEnabled() -> Keeper.Show.UNOONE_OFF
            !ReminderRuntime.optedIn(app) -> Keeper.Show.PAUSED
            !ReminderRuntime.notificationsAllowed(app) -> Keeper.Show.NOTIFICATIONS_OFF
            else -> Keeper.Show.OK
        }
    },
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val context = context.applicationContext
    private val organizer by lazy { LocalOrganizer(this.context, db) }
    private val lock = Mutex()

    /** A reminder waiting for something the phone will see. */
    data class Waiting(val id: Long, val title: String, val trigger: Keeper.Trigger, val madeAt: Long)

    private data class Pending(val title: String, val at: Long)
    @Volatile private var awaitingWhen: Pending? = null
    private data class Made(val reminderId: String?, val waitingId: Long?, val at: Long)
    @Volatile private var lastMade: Made? = null
    @Volatile private var waitingCache: List<Waiting>? = null

    private fun local(now: Long): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone())
    private val open = setOf("READY", "NOTIFIED", "UNKNOWN", "BLOCKED", "CLAIMED")
    private suspend fun openReminders(): List<LocalReminderEntity> = db.localReminderDao().snapshot().filter { it.state in open }

    // ---------------- waiting rows (type "event_reminder" in the memories table; no schema change) ----------------

    private fun encode(w: Waiting): String {
        val (kind, arg) = when (val t = w.trigger) {
            is Keeper.Trigger.MessageFrom -> "from" to t.name
            Keeper.Trigger.MoneyIn -> "money" to ""
            Keeper.Trigger.Charging -> "charging" to ""
            Keeper.Trigger.Unlock -> "unlock" to ""
        }
        return listOf("e1", w.madeAt.toString(), kind, arg.replace(SEP, " "), w.title.replace(SEP, " ")).joinToString(SEP)
    }
    private fun decode(id: Long, raw: String?): Waiting? {
        val p = raw?.split(SEP) ?: return null
        if (p.size != 5 || p[0] != "e1") return null
        val trigger = when (p[2]) {
            "from" -> Keeper.Trigger.MessageFrom(p[3]); "money" -> Keeper.Trigger.MoneyIn
            "charging" -> Keeper.Trigger.Charging; "unlock" -> Keeper.Trigger.Unlock
            else -> return null
        }
        return Waiting(id, p[4], trigger, p[1].toLongOrNull() ?: return null)
    }
    suspend fun waiting(): List<Waiting> = waitingCache ?: db.memoryDao().getByTypeList(TYPE).mapNotNull { decode(it.id, it.value) }.sortedBy { it.madeAt }.also { waitingCache = it }
    private suspend fun dropWaiting(id: Long) {
        waitingCache = null
        val row = db.memoryDao().getByIdOnce(id) ?: return
        db.memoryDao().delete(row); attempt { onMemoryDeleted(row) }
    }

    // ---------------- the conversation lane ----------------

    /** The reply, or null when the sentence is not for the Keeper (then nothing was read, changed or remembered). */
    suspend fun handle(input: String, voiceLocked: Boolean = false): String? = lock.withLock {
        val now = clock()
        val pending = awaitingWhen?.takeIf { now - it.at <= ANSWER_WINDOW_MS }
        awaitingWhen = null
        if (pending != null) {
            // Only a bare time answers "When should I remind you?" — anything else is a new sentence.
            val answer = WhenParser.parse(input, local(now))
            if (answer != null && !answer.unclear && answer.rest.length <= 3)
                return@withLock if (voiceLocked) Keeper.VOICE_LOCKED else saveTimed(pending.title, answer, now)
        }
        val ask = Keeper.parse(input) ?: return@withLock null
        if (voiceLocked) return@withLock when (ask) {
            // Hearing is allowed by any voice; changing is not. A short word that has nothing to act on is not this lane's.
            Keeper.Ask.ListReminders, is Keeper.Ask.FindNotes -> attempt { answer(ask, now) }.getOrNull()
            is Keeper.Ask.Done -> if (ask.what.isNotEmpty() || justShown(now) != null) Keeper.VOICE_LOCKED else null
            is Keeper.Ask.Snooze -> if (justShown(now) != null) Keeper.VOICE_LOCKED else null
            is Keeper.Ask.Cancel -> if (ask.what.isNotEmpty() || lastMade?.let { now - it.at <= ANSWER_WINDOW_MS } == true) Keeper.VOICE_LOCKED else null
            else -> Keeper.VOICE_LOCKED
        }
        attempt { answer(ask, now) }.getOrElse { "I could not do that just now. Nothing was changed." }
    }

    /** A sentence that is not a bare time ends a "When should I remind you?" that was left unanswered — whichever lane answers it. */
    fun conversationMoved(text: String) {
        val pending = awaitingWhen ?: return
        val bareTime = WhenParser.parse(text, local(clock()))?.let { !it.unclear && it.rest.length <= 3 } == true
        if (!bareTime || clock() - pending.at > ANSWER_WINDOW_MS) awaitingWhen = null
    }

    /** "cancel that" undoes only the thing just made: any other sentence in between ends that. */
    fun forgetLastMade(text: String) { if (Keeper.parse(text).let { it !is Keeper.Ask.Cancel || it.what.isNotEmpty() }) lastMade = null }

    private suspend fun answer(ask: Keeper.Ask, now: Long): String? = when (ask) {
        is Keeper.Ask.Remind -> remind(ask.body, now)
        is Keeper.Ask.RemindWhen -> remindWhen(ask, now)
        is Keeper.Ask.CannotTell -> Keeper.cannotTell(ask.what)
        is Keeper.Ask.Note -> note(ask.text, now)
        is Keeper.Ask.FindNotes -> findNotes(ask.about)
        Keeper.Ask.ListReminders -> list(now)
        is Keeper.Ask.Done -> done(ask.what, now)
        is Keeper.Ask.Snooze -> snooze(ask.whenText, now)
        is Keeper.Ask.Cancel -> cancel(ask.what, now)
    }

    private fun title(raw: String): String = raw.replace(Regex("(?i)^(?:to|that|about|ki)\\s+"), "").trim().take(Keeper.MAX_TITLE)

    private suspend fun remind(body: String, now: Long): String {
        if (body.isBlank()) return Keeper.ASK_WHAT
        WhenParser.unsupportedRepeat(body)?.let { return "I can repeat every day, every weekday, every week or every month — not \"$it\" yet. Nothing was saved." }
        val read = WhenParser.parse(body, local(now))
        if (read == null) {
            val what = title(body)
            if (what.isBlank()) return Keeper.ASK_WHAT
            awaitingWhen = Pending(what, now)
            return Keeper.ASK_WHEN
        }
        if (read.unclear) return Keeper.UNSURE
        if (read.past) return Keeper.PAST
        val what = title(read.rest)
        if (what.isBlank()) return Keeper.ASK_WHAT
        return saveTimed(what, read, now)
    }

    private suspend fun saveTimed(what: String, read: WhenParser.Result, now: Long): String {
        if (read.unclear) return Keeper.UNSURE
        if (read.past) return Keeper.PAST
        // A reminder is shown on the screen and read aloud: it never holds a PIN, a password or a code.
        if (LivingMemory.isSecret(what)) return LivingMemory.SECRET_REFUSAL
        val schedule = ReminderSchedule(read.at.toLocalDate(), read.at.toLocalTime(), zone(), ReminderRecurrence.valueOf(read.repeat.name))
        val before = db.localReminderDao().snapshot().map { it.id }.toSet()
        try { organizer.save(what, schedule) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            return when {
                e.message?.contains("500") == true -> Keeper.TOO_MANY
                e.message?.contains("disabled", true) == true || e.message?.contains("stopped", true) == true -> Keeper.OFF
                e.message?.contains("future", true) == true -> Keeper.PAST
                else -> "I could not save that reminder. Nothing was saved."
            }
        }
        lastMade = Made(db.localReminderDao().snapshot().firstOrNull { it.id !in before }?.id, null, now)
        return Keeper.saved(what, read.at, local(now), read.repeat, read.assumed, show())
    }

    private suspend fun remindWhen(ask: Keeper.Ask.RemindWhen, now: Long): String {
        val what = title(ask.title)
        if (what.isBlank()) return Keeper.ASK_WHAT
        if (LivingMemory.isSecret(what)) return LivingMemory.SECRET_REFUSAL
        if (waiting().size >= MAX_WAITING) return "You already have $MAX_WAITING reminders waiting for something. Cancel one first."
        val row = MemoryEntity(key = "event:${UUID.randomUUID()}", value = encode(Waiting(0, what, ask.trigger, now)), type = TYPE, createdAt = now, updatedAt = now)
        val id = db.memoryDao().insert(row)
        waitingCache = null
        attempt { onMemoryChanged(id) }
        lastMade = Made(null, id, now)
        val needsAccess = (ask.trigger is Keeper.Trigger.MessageFrom || ask.trigger == Keeper.Trigger.MoneyIn) && !accessGranted()
        return Keeper.savedWhen(what, ask.trigger) + if (needsAccess) " " + Keeper.NEEDS_ACCESS else ""
    }

    private suspend fun note(text: String, now: Long): String {
        if (LivingMemory.isSecret(text)) return LivingMemory.SECRET_REFUSAL
        val body = text.take(4000)
        val id = db.noteDao().insert(NoteEntity(title = body.take(60), content = body, tags = TAG, createdAt = now, updatedAt = now))
        attempt { onNoteSaved(id) }
        val today = local(now).toLocalDate()
        val on = LivingMemory.dated(listOf(LivingMemory.Fact(id, body, now)), zone(), today).firstOrNull()?.second
        return Keeper.noted(body.take(200), on?.let { if (it == today) "today" else "on " + it.format(DAY) })
    }

    private suspend fun findNotes(about: String): String {
        val notes = db.noteDao().recent(NOTE_SCAN).filterNot { LivingMemory.isSecret("${it.title} ${it.content}") }
        val hits = Keeper.matching(about, notes) { "${it.title} ${it.content}" }
        if (hits.isEmpty()) return Keeper.noNotes(about)
        val lines = hits.take(3).map { n ->
            val day = Instant.ofEpochMilli(n.createdAt).atZone(zone()).toLocalDate().format(DAY)
            "$day: \"${n.content.ifBlank { n.title }.take(400)}\""
        }
        return "From your notes —\n" + lines.joinToString("\n") + if (hits.size > 3) "\n(and ${hits.size - 3} more in Notes)" else ""
    }

    private suspend fun list(now: Long): String {
        val rows = openReminders().sortedBy { it.dueAt }
        val wait = waiting()
        if (rows.isEmpty() && wait.isEmpty()) return Keeper.NO_REMINDERS
        val nowLocal = local(now)
        fun at(r: LocalReminderEntity) = WhenParser.say(local(r.dueAt), nowLocal)
        val late = rows.filter { it.state != "READY" || it.dueAt < now - LATE_MS }
        val ahead = rows - late.toSet()
        return buildString {
            if (late.isNotEmpty()) append("Not marked done: ").append(late.take(5).joinToString("; ") { "\"${it.title}\" (${at(it)})" }).append(".\n")
            if (ahead.isNotEmpty()) append("Coming up: ").append(ahead.take(8).joinToString("; ") { "${at(it)} — \"${it.title}\"" + repeatText(it) }).append('.')
                .append(if (ahead.size > 8) " And ${ahead.size - 8} more." else "").append('\n')
            if (wait.isNotEmpty()) append("Waiting: ").append(wait.take(5).joinToString("; ") { "${Keeper.whenText(it.trigger)} — \"${it.title}\"" }).append('.')
        }.trim()
    }
    private fun repeatText(r: LocalReminderEntity) = when (r.recurrence) { "DAILY" -> " (every day)"; "WEEKDAYS" -> " (weekdays)"; "WEEKLY" -> " (every week)"; "MONTHLY" -> " (every month)"; else -> "" }

    /** The reminder that was shown most recently — within the last ten minutes, and not already answered. */
    private suspend fun justShown(now: Long): LocalReminderEntity? =
        openReminders().filter { r -> r.notifiedAt?.let { now - it in 0..SHOWN_WINDOW_MS } == true && !answered(r) }.maxByOrNull { it.notifiedAt!! }

    /** A repeating reminder whose last showing the owner has already marked done. */
    private fun answered(r: LocalReminderEntity): Boolean = r.recurrence != "NONE" && (r.completedAt ?: 0) >= (r.notifiedAt ?: Long.MAX_VALUE)

    private suspend fun done(what: String, now: Long): String? {
        val row = if (what.isEmpty()) justShown(now) ?: return null else {
            val hits = Keeper.matching(what, openReminders()) { it.title }
            when (hits.size) { 0 -> return null; 1 -> hits[0]; else -> return Keeper.which(hits.map { it.title }) }
        }
        return markDone(row, now)
    }

    suspend fun markDone(row: LocalReminderEntity, now: Long = clock()): String {
        // Done twice for the same showing (once on the reminder, once in words) must not skip the next one.
        if (answered(row) && row.state == "READY") return Keeper.alreadyDone(row.title, WhenParser.say(local(row.dueAt), local(now)))
        try { organizer.done(row) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return Keeper.CHANGED }
        val next = db.localReminderDao().get(row.id)?.takeIf { it.state == "READY" }?.let { WhenParser.say(local(it.dueAt), local(now)) }
        return Keeper.done(row.title, next)
    }

    private suspend fun snooze(whenText: String, now: Long): String? {
        val row = justShown(now) ?: return null
        return snoozeRow(row, whenText, now)
    }

    suspend fun snoozeRow(row: LocalReminderEntity, whenText: String, now: Long = clock()): String {
        val nowLocal = local(now)
        var took = ""
        val until = when {
            whenText.isBlank() -> nowLocal.plusMinutes(10)
            whenText.equals("later", true) -> nowLocal.plusHours(1)
            else -> {
                // "snooze 1 hour" means "in 1 hour". The words must be a time and nothing else.
                val read = listOf(whenText, "in $whenText").firstNotNullOfOrNull { c -> WhenParser.parse(c, nowLocal)?.takeIf { !it.unclear && it.rest.length <= 3 } }
                    ?: return Keeper.CANNOT_READ_TIME
                if (read.past || !read.at.isAfter(nowLocal)) return Keeper.PAST
                if (read.assumed.isNotEmpty()) took = " I took ${read.assumed.joinToString("; ")}."
                read.at
            }
        }
        // Rounded up, so it never rings before the time that is said back.
        val minutes = ((java.time.Duration.between(nowLocal, until).seconds + 59) / 60).coerceAtLeast(1)
        if (minutes > 10080) return "I can move a reminder by up to 7 days. For later than that, make a new one."
        try { organizer.snooze(row, minutes) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return Keeper.CHANGED }
        return Keeper.snoozed(row.title, WhenParser.say(until, nowLocal)) + took
    }

    private suspend fun cancel(what: String, now: Long): String? {
        if (what.isEmpty()) {
            val made = lastMade?.takeIf { now - it.at <= ANSWER_WINDOW_MS } ?: return null
            lastMade = null
            made.waitingId?.let { id -> val w = waiting().firstOrNull { it.id == id } ?: return Keeper.CHANGED; dropWaiting(id); return Keeper.cancelled(w.title) }
            val row = made.reminderId?.let { db.localReminderDao().get(it) } ?: return Keeper.CHANGED
            try { organizer.delete(row) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return Keeper.CHANGED }
            return Keeper.cancelled(row.title)
        }
        val timed = Keeper.matching(what, openReminders()) { it.title }
        val wait = Keeper.matching(what, waiting()) { it.title }
        return when {
            timed.size + wait.size == 0 -> Keeper.NOTHING_TO_MARK
            timed.size + wait.size > 1 -> Keeper.which(timed.map { it.title } + wait.map { it.title })
            wait.size == 1 -> { dropWaiting(wait[0].id); Keeper.cancelled(wait[0].title) }
            else -> try { organizer.cancel(timed[0]); Keeper.cancelled(timed[0].title) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { Keeper.CHANGED }
        }
    }

    /** Cancels one waiting reminder, by itself — from the screen, where there is no doubt which one is meant. */
    suspend fun cancelWaiting(id: Long): String = lock.withLock {
        val w = waiting().firstOrNull { it.id == id } ?: return@withLock Keeper.CHANGED
        dropWaiting(id)
        Keeper.cancelled(w.title)
    }

    // ---------------- what the phone sees ----------------

    /** Called for every notification UnoOne is allowed to keep. Fires waiting reminders and closes paid bills. */
    suspend fun onSignal(app: String, title: String, text: String, at: Long) {
        val signal = LifeFacts.Signal(app, title, text, at)
        val now = clock()
        // Only what arrives now counts: a message already in the shade when access was given, or replayed later, fires nothing.
        if (at < now - FRESH_MS || at > now + 60_000) return
        val waitingNow = attempt { waiting() }.getOrDefault(emptyList())
        for (w in waitingNow) {
            if (at < w.madeAt) continue
            val reason = when (val t = w.trigger) {
                is Keeper.Trigger.MessageFrom -> when {
                    notAMessage.containsMatchIn(text) -> null
                    LifeFacts.isPersonal(signal) -> if (sameSender(LifeFacts.tidyTitle(title), t.name)) "${LifeFacts.tidyTitle(title)} messaged" else null
                    else -> if (sameBusiness(title, t.name)) "${title.trim().take(30)} messaged" else null
                }
                Keeper.Trigger.MoneyIn -> if (!LifeFacts.isPersonal(signal) && isMoneyIn(text)) "a message says money came in" else null
                else -> null
            } ?: continue
            attempt { fire(w, reason) } // one that cannot be saved must not stop the others
        }
        val paid = LifeFacts.paidKind(signal) ?: return
        val open = attempt { openReminders() }.getOrDefault(emptyList())
        // Only a receipt that came after the reminder was made, for the same kind of bill, and only a reminder to pay.
        for (row in open) if (at >= row.createdAt && Keeper.isPayment(row.title) && LifeFacts.kindOf(row.title) == paid)
            attempt { organizer.closedBySignal(row, "a payment message for the ${paid.lowercase(Locale.ROOT)} arrived") }
    }

    suspend fun onCharging() { attempt { waiting() }.getOrDefault(emptyList()).filter { it.trigger == Keeper.Trigger.Charging }.forEach { attempt { fire(it, "the charger was plugged in") } } }
    suspend fun onUnlock() { attempt { waiting() }.getOrDefault(emptyList()).filter { it.trigger == Keeper.Trigger.Unlock }.forEach { attempt { fire(it, "you unlocked the phone") } } }

    /** The waiting reminder becomes an ordinary one, due in a few seconds; it stops waiting only once that is saved. */
    private suspend fun fire(w: Waiting, reason: String) = lock.withLock {
        if (waiting().none { it.id == w.id }) return@withLock
        val text = "${w.title.take((Keeper.MAX_TITLE - reason.length - 4).coerceAtLeast(20))} — $reason".take(Keeper.MAX_TITLE)
        // The due time is taken at the moment of saving; if the phone was slow, once more a minute out.
        var saved = false
        for (delay in listOf(FIRE_DELAY_S, 60L)) {
            val at = local(clock()).plusSeconds(delay)
            saved = attempt { organizer.save(text, ReminderSchedule(at.toLocalDate(), at.toLocalTime(), zone(), ReminderRecurrence.NONE), expectedGeneration = GlobalTaskCancellation.generation) }.isSuccess
            if (saved) break
        }
        if (saved) dropWaiting(w.id)
    }

    // ---------------- honesty about lateness ----------------

    /** Reminders that were due and have not been shown, or were shown late — said once the owner is back. */
    suspend fun missed(now: Long = clock()): List<String> = attempt {
        val nowLocal = local(now)
        db.localReminderDao().snapshot().mapNotNull { r ->
            val due = WhenParser.say(local(r.dueAt), nowLocal)
            when {
                r.state == "READY" && r.dueAt < now - LATE_MS -> "\"${r.title}\" was due $due and has not been shown yet."
                r.state == "BLOCKED" || r.state == "UNKNOWN" -> "\"${r.title}\" was due $due and may not have been shown."
                r.state == "NOTIFIED" && r.recurrence == "NONE" && (r.notifiedAt ?: 0) - r.dueAt > LATE_MS && now - (r.notifiedAt ?: 0) < DAY_MS ->
                    "\"${r.title}\" was due $due but was shown ${((r.notifiedAt!! - r.dueAt) / 60_000)} minutes late."
                else -> null
            }?.let { r.dueAt to it }
        }.sortedByDescending { it.first }.take(5).map { it.second }
    }.getOrDefault(emptyList())

    // ---------------- notes make UnoOne smarter ----------------

    /** Notes that bear on a question, for the brain to answer from — the owner's own words, dated. */
    suspend fun notesFor(question: String): List<String> = attempt {
        LivingMemory.relevant(question, safeNotes(), max = 3)
    }.getOrDefault(emptyList())

    /** Every note as the owner's dated words — except one that holds a PIN, a password or a code, however it got into Notes. */
    private suspend fun safeNotes(): List<LivingMemory.Fact> = db.noteDao().recent(NOTE_SCAN)
        .map { LivingMemory.Fact(it.id, it.content.ifBlank { it.title }.take(300), it.createdAt) }.filterNot { LivingMemory.isSecret(it.text) }

    /** Notes with a day in them, for "Your day". */
    suspend fun datedNotes(today: java.time.LocalDate): List<DayBrief.Remembered> = attempt {
        LivingMemory.dated(safeNotes(), zone(), today).map { (f, day) -> DayBrief.Remembered(f.text, day, f.toldAt) }
    }.getOrDefault(emptyList())

    companion object {
        const val TYPE = "event_reminder"
        const val TAG = "keeper"
        const val MAX_WAITING = 50
        private const val SEP = "\u001F"
        private const val ANSWER_WINDOW_MS = 2 * 60_000L
        private const val SHOWN_WINDOW_MS = 10 * 60_000L
        private const val FRESH_MS = 10 * 60_000L
        /** A call or a reaction is not a message. */
        private val notAMessage = Regex("(?i)^(?:incoming|missed|ongoing|outgoing)\\s+(?:voice\\s+|video\\s+)?call\\b|^(?:voice|video)\\s+call\\b|\\breacted\\s+(?:to|with)\\b|^📞|^📹|^calling")
        private const val LATE_MS = 2 * 60_000L
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val FIRE_DELAY_S = 5L
        private const val NOTE_SCAN = 300
        private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

        private fun norm(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC).lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        /** The whole name, or a single-word name that is the sender's first word. A group title ("Family: Rahul") never matches. */
        fun sameSender(senderTitle: String, name: String): Boolean {
            val s = norm(senderTitle); val n = norm(name)
            if (s.isEmpty() || n.isEmpty() || s.any { it in ":@&+/,|" }) return false
            // A one-word name matches a one- or two-word sender ("Rahul", "Rahul Verma") — not "Rahul Birthday Plan".
            return s == n || (' ' !in n && s.split(' ').let { it.first() == n && it.size <= 2 })
        }
        /** A business sender ("AD-HDFCBK", "Amazon") for a name the owner gave as a business ("HDFC", "Amazon"). */
        fun sameBusiness(senderTitle: String, name: String): Boolean {
            val n = norm(name).replace(" ", "")
            return n.length >= 4 && norm(senderTitle).replace(Regex("[^\\p{L}\\p{N}]"), "").contains(n)
        }

        private val credited = Regex("(?i)\\b(?:credited|deposited)\\b|\\breceived\\s+(?:from|in|into|to)\\b|\\bhas\\s+been\\s+received\\s+in\\b")
        private val account = Regex("(?i)\\b(?:a/c|acct?|account|bank|upi|neft|imps|rtgs|wallet|avl\\.?\\s*bal|balance)\\b")
        private val sharedCode = Regex("(?i)(?:never|do\\s+not|don'?t)\\s+share[^.]{0,30}\\botp\\b")
        private val amount = Regex("(?i)(?:rs\\.?|inr|₹)\\s*[\\d,]+(?:\\.\\d{1,2})?")
        private val notMoneyIn = Regex("(?i)\\b(?:otp|debited|will\\s+be|due\\s+(?:on|date|by)|is\\s+due|request(?:ed)?|failed|declined|reversed|unsuccessful|offer|loan|win|won|cashback|bonus|reward|points|coupon|voucher|eligible|pre-?approved|apply|order|your\\s+payment)\\b")
        /** A bank-style message saying money arrived in an account — not an offer, a reward, an order, a request, a debit or a code. */
        fun isMoneyIn(text: String): Boolean {
            val t = sharedCode.replace(text, " ") // "Never share OTP" is a bank's standing warning, not a code
            return credited.containsMatchIn(t) && amount.containsMatchIn(t) && account.containsMatchIn(t) && !notMoneyIn.containsMatchIn(t)
        }
    }
}

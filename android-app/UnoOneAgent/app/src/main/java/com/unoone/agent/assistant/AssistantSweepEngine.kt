package com.unoone.agent.assistant

import kotlinx.coroutines.sync.withLock
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.AssistantRuntimeEntity

/**
 * The assistant sweep — the 24/7 engine's tick, ported from the desktop 90s worker's
 * phase discipline with Android scheduling realities:
 *
 *  Phase 1 (collect): load runtime row (cursors/prefs) or seed it.
 *  Phase 2 (derive): drain WhatsApp notification events past the committed cursor into
 *    assistant_messages (idempotent), compute digest lines + due reminders.
 *  Phase 3 (commit): cursors + alert bookkeeping commit together (a crash mid-sweep
 *    re-derives from the last committed cursor, exactly like the desktop at-least-once
 *    contract), then — only if quiet hours and the hourly cap allow — the caller is told
 *    to post one digest alert.
 *
 * Intentionally NOT in this generation: model derivation (a cold multi-GB brain load
 * inside a background worker is unsafe — the desktop lane only ever reads a RESIDENT
 * model; the phone engine will grow its derivation lane with the residency policy, not
 * before), and any WhatsApp SEND path (replying stays the user-review draft lane).
 *
 * 2026-11-15 owner digest round (both 100% local, read-only, deterministic, no model):
 * D2 — [MailImportanceScorer] ranks Gmail/Calendar arrivals near today plus outstanding
 * reminders into a "What matters today" digest section (honest nothing-line when local
 * data was in scope and nothing scored). D3 — [CommitmentDetector] resurfaces a FEW
 * unconfirmed commitments the owner wrote in notes/memories, each with a copy-ready
 * "Remind me to …" command that only OPENS the existing review dialog — nothing is ever
 * created automatically, and commitments already covered by an existing reminder are
 * never resurfaced.
 */
object AssistantSweepEngine {
    const val MAX_MESSAGES_PER_SWEEP = 36
    const val TRAIL_RETENTION = 150
    const val MESSAGE_RETENTION = 300
    // D3 scan bounds: the newest 50 notes and the user-meaningful preference/correction
    // memory projections (the DAO caps those at 32 rows each). READ-ONLY; nothing here
    // writes back to the scanned stores.
    const val COMMITMENT_SCAN_NOTES = 50
    val COMMITMENT_MEMORY_TYPES = listOf("preference", "correction")
    // Reminders still outstanding from the owner's point of view (CLAIMED/UNKNOWN are
    // transient delivery states; DONE/CANCELLED are not commitments).
    val OUTSTANDING_REMINDER_STATES = setOf("READY", "NOTIFIED", "BLOCKED")
    private const val RUNTIME_ID = "runtime"

    /**
     * Opaque two-phase commit receipt. [stateBefore] is what the sweep stored; after posting
     * the worker confirms with what really happened:
     *  - the digest reached the screen (or there was none) → [stateAfter]: hourly cap counted,
     *    channel markers and shown-state advanced;
     *  - only other alerts (due reminders) were posted → [stateCapOnly]: the cap is counted
     *    so a failing digest cannot be retried without limit, but markers stay put and the
     *    digest is offered again.
     */
    data class DeliveryReceipt(
        val stateBefore: String,
        val stateAfter: String,
        val stateCapOnly: String,
        val noteAfter: String,
    )

    sealed interface SweepAlert {
        data class Digest(
            val heading: String,
            val body: String,
            /** D3: the body contains unconfirmed commitments; the worker may attach one
             *  honest hand-off action ("Set reminder") that only OPENS the organizer. */
            val hasReminderAskBack: Boolean = false,
        ) : SweepAlert
        data class ReminderDue(val title: String) : SweepAlert
    }

    data class SweepOutcome(
        val alerts: List<SweepAlert>,
        val note: String,
        val derivedMessages: Int,
        /**
         * Set only by [sweepForDelivery] when alerts were produced: the caller must post
         * the alerts and then call [confirmDelivered] with this receipt. Until then the
         * markers, shown-state and hourly cap are NOT advanced, so an alert that never
         * reached the screen is produced again on the next tick (at-least-once).
         */
        val delivery: DeliveryReceipt? = null,
    ) {
        companion object { val NONE = SweepOutcome(emptyList(), "", 0) }
    }

    /** Serialises sweeps and state edits (dismiss) so neither can overwrite the other's commit. */
    private val stateLock = kotlinx.coroutines.sync.Mutex()

    /**
     * [canPost] = the caller verified it can actually put a notification on screen right now
     * (permission granted, notifications and the channel enabled). When false the sweep
     * still drains intake but treats every alert as held back: markers, shown-state and the
     * hourly cap do not move, so nothing is recorded as delivered that was never shown.
     */
    suspend fun sweep(db: UnoOneDatabase, now: Long, canPost: Boolean = true): SweepOutcome =
        stateLock.withLock { sweepLocked(db, now, canPost, deferDelivery = false) }

    /**
     * The worker's entry point. Same sweep, but when alerts are produced the delivery
     * bookkeeping is NOT committed; it is returned as [SweepOutcome.delivery] and committed
     * by [confirmDelivered] only after the notifications were really handed to Android.
     */
    suspend fun sweepForDelivery(db: UnoOneDatabase, now: Long, canPost: Boolean): SweepOutcome =
        stateLock.withLock { sweepLocked(db, now, canPost, deferDelivery = true) }

    /**
     * Owner-configurable morning-brief window (2026-11-26, owner request): read-modify-write
     * of ONLY the two brief-hour fields in the stored prefs JSON. Everything else on the runtime
     * row — the WhatsApp cursor, digest marks, sweep counters, last note — is preserved untouched,
     * so changing the window can never lose sweep state. Validation lives in AssistantPrefs.decode
     * AND here: an inverted or out-of-window pair is refused with an honest message, never stored.
     */
    suspend fun setBriefWindow(db: UnoOneDatabase, fromHour: Int, untilHour: Int): Boolean {
        if (fromHour !in 0..23 || untilHour !in 1..24 || fromHour >= untilHour) return false
        stateLock.withLock {
            val dao = db.assistantRuntimeDao()
            val existing = dao.get()
            val prefs = AssistantPrefs.decode(existing?.prefsJson)
            val updated = prefs.copy(briefFromHour = fromHour, briefUntilHour = untilHour)
            commitRuntime(dao, existing, updated, existing?.waCursor ?: 0L,
                existing?.digestStateJson ?: "{}", existing?.lastNote ?: "",
                existing?.sweeps ?: 0L, System.currentTimeMillis())
        }
        return true
    }

    /**
     * Second phase of [sweepForDelivery]. Applies the receipt only if the stored state is
     * still exactly the state the sweep saw (nothing else — a dismiss, another sweep —
     * changed it in between); otherwise it changes nothing and returns false, and the next
     * tick simply derives the digest again.
     */
    suspend fun confirmDelivered(
        db: UnoOneDatabase,
        receipt: DeliveryReceipt,
        digestPosted: Boolean = true,
    ): Boolean = stateLock.withLock {
        val dao = db.assistantRuntimeDao()
        val row = dao.get() ?: return@withLock false
        if (row.digestStateJson != receipt.stateBefore) return@withLock false
        dao.upsert(row.copy(
            digestStateJson = if (digestPosted) receipt.stateAfter else receipt.stateCapOnly,
            lastNote = (if (digestPosted) receipt.noteAfter else "alert shown; digest could not be shown and is kept for the next check").take(200),
        ))
        true
    }

    private suspend fun sweepLocked(db: UnoOneDatabase, now: Long, canPost: Boolean, deferDelivery: Boolean): SweepOutcome {
        val runtimeDao = db.assistantRuntimeDao()
        val existing = runtimeDao.get()
        val prefs = AssistantPrefs.decode(existing?.prefsJson)
        if (!prefs.enabled) {
            val note = "assistant disabled; sweep skipped"
            commitRuntime(runtimeDao, existing, prefs, 0, "", note, existing?.sweeps ?: 0, now)
            return SweepOutcome.NONE.copy(note = note)
        }

        // Phase 2: WhatsApp + Gmail + Calendar intake past the committed cursor (oldest first,
        // bounded). 2026-11-15 owner cure: popups were WhatsApp-only, Gmail/Calendar events sat
        // in capture forever and never reached a digest. The single shared cursor stays
        // at-least-once correct because Room event ids rise monotonically across all packages
        // and this drain now reconsiders EVERY event from both families past the cursor.
        // Gmail/Calendar events OLDER than the last committed WhatsApp cursor were never
        // consumed by the old drain (their ids precede it) — honestly outside this lane's
        // reach; the bounded capture retention window is their source going forward.
        val events = db.notificationEventDao()
            .afterId(existing?.waCursor ?: 0L, WhatsAppIntake.PACKAGES + GoogleIntake.PACKAGES, MAX_MESSAGES_PER_SWEEP)
        val seenAt = now
        val parsed = events.mapNotNull { WhatsAppIntake.parse(it, seenAt) ?: GoogleIntake.parse(it, seenAt) }
        // Upgrade seeding (once): a phone that already swept under the old engine holds stored
        // rows the old digest kept re-announcing. Start each channel's marker at what is
        // stored BEFORE this tick's arrivals, so the first new-engine digest carries only
        // what truly arrived now. A fresh install (no prior sweeps) is not seeded.
        val upgradeSeed: Map<String, Long> =
            if ((existing?.sweeps ?: 0L) > 0L && DigestPolicy.isLegacyState(existing?.digestStateJson)) {
                DigestPolicy.MARK_CHANNELS.mapNotNull { channel ->
                    db.assistantMessageDao().maxEventIdForChannel(channel)?.let { channel to it }
                }.toMap()
            } else emptyMap()
        val inserted = db.assistantMessageDao().insertAll(parsed).count { it != -1L }
        db.assistantMessageDao().retainNewest(MESSAGE_RETENTION)

        // The cursor is the LAST CONSUMED intake event id, so a burst beyond the sweep
        // cap stays pending and the next tick drains the remainder (at-least-once).
        val consumedMax = events.lastOrNull()?.id ?: (existing?.waCursor ?: 0L)

        // Round 1 (2026-11-16) digest truthfulness. The digest used to be rebuilt from the
        // newest STORED rows on every tick, so one WhatsApp message re-alerted every 15
        // minutes forever. It now carries only arrivals past each channel's last-alerted
        // marker, and the markers advance ONLY when a digest is actually posted (a digest
        // suppressed by quiet hours or the hourly cap stays pending for the next allowed tick).
        val alertState = DigestPolicy.decodeAlertState(existing?.digestStateJson)
            .let { if (upgradeSeed.isEmpty()) it else it.copy(marks = upgradeSeed + it.marks) }
        val today = DigestPolicy.localDay(now)
        val messageDao = db.assistantMessageDao()
        val waNew = messageDao.newForChannel(WhatsAppIntake.CHANNEL, alertState.mark(WhatsAppIntake.CHANNEL), DigestPolicy.MAX_LINES)
        val gmailNew = messageDao.newForChannel(GoogleIntake.GMAIL, alertState.mark(GoogleIntake.GMAIL), DigestPolicy.MAX_LINES)
        val calendarNew = messageDao.newForChannel(GoogleIntake.CALENDAR, alertState.mark(GoogleIntake.CALENDAR), DigestPolicy.MAX_LINES)
        val digestLines = DigestPolicy.unifiedDigest(
            waNew.map { it.sender to it.text },
            gmailNew.map { it.sender to it.text },
            calendarNew.map { it.sender to it.text },
        )
        val pendingArrivals = DigestPolicy.MARK_CHANNELS.sumOf { messageDao.countNewForChannel(it, alertState.mark(it)) }
        val overflow = DigestPolicy.overflowLine(pendingArrivals - digestLines.size)
        val dueReminders = db.localReminderDao().due(now, DigestPolicy.MAX_LINES)
            .map { it.title }

        // D2: the local importance scorer ranks what actually exists on this phone —
        // gmail/calendar arrivals near today plus outstanding reminders (delivered-blocked
        // and delivered-unseen rows are still outstanding commitments of the owner). It reads
        // the recent STORED rows (importance is about today, not only about what is new);
        // repetition is bounded by the once-per-local-day shown state below.
        val gmailMessages = messageDao.recentForChannel(GoogleIntake.GMAIL, DigestPolicy.MAX_LINES)
        val calendarMessages = messageDao.recentForChannel(GoogleIntake.CALENDAR, DigestPolicy.MAX_LINES)
        val outstandingReminders = db.localReminderDao().snapshot()
            .filter { it.state in OUTSTANDING_REMINDER_STATES }
        val importanceInputs = buildList {
            gmailMessages.forEach { add(MailImportanceScorer.Item(MailImportanceScorer.CHANNEL_GMAIL, it.sender, it.text, it.postedAt)) }
            calendarMessages.forEach { add(MailImportanceScorer.Item(MailImportanceScorer.CHANNEL_CALENDAR, it.sender, it.text, it.postedAt)) }
            outstandingReminders.forEach { add(MailImportanceScorer.Item(MailImportanceScorer.CHANNEL_REMINDER, it.title, it.title, it.updatedAt, it.dueAt)) }
        }
        // Rank EVERYTHING first, drop what was already surfaced today, THEN cap — otherwise
        // the top items, once shown, would hold their slots all day and lower-ranked items
        // could never surface.
        val importanceRanked = MailImportanceScorer.rank(importanceInputs, now, maxItems = Int.MAX_VALUE)
        val nothingMatters = DigestPolicy.isNothingOnly(importanceRanked, hadCandidates = importanceInputs.isNotEmpty())
        // Once per local day per item: a scored item already surfaced today is not re-sent.
        val importanceScored = importanceRanked.filterNot { alertState.shownOn(importanceKey(it), today) }
            .take(MailImportanceScorer.MAX_ITEMS)
        // The nothing-line is deliberately NOT a notification (see isNothingOnly): it rides
        // the runtime note, which the Notification intake screen shows in-app.
        val importanceSection = DigestPolicy.importanceSection(importanceScored, hadCandidates = false)

        // D3: unconfirmed commitments from the owner's own local writing (newest notes
        // first, bounded), deduped against reminder titles that already exist.
        val commitmentSourcesNotes = db.noteDao().recent(COMMITMENT_SCAN_NOTES)
            .map { it.title to it.content }
        val commitmentSourcesMemories = buildList {
            for (type in COMMITMENT_MEMORY_TYPES) {
                try {
                    db.memoryDao().getContextCandidates(type).forEach { candidate ->
                        add((candidate.key ?: "") to (candidate.value ?: ""))
                    }
                } catch (_: Exception) { /* a failed read drops the leg, like every context source */ }
            }
        }.filter { it.second.isNotBlank() }
        // Round 1: a dismissed commitment never returns; an undismissed one resurfaces at
        // most once per local day (was: every tick, forever). Filtering happens BEFORE the
        // ≤2 cap so a dismissed row cannot starve the next commitment of its slot.
        val commitments = CommitmentDetector.resurface(
            notes = commitmentSourcesNotes,
            memories = commitmentSourcesMemories,
            reminderTitles = outstandingReminders.map { it.title },
            max = Int.MAX_VALUE,
        ).filterNot { commitmentKey(it.text) in alertState.dismissed || alertState.shownOn(commitmentKey(it.text), today) }
            .take(CommitmentDetector.MAX_RESURFACED)
        val commitmentsSection = DigestPolicy.commitmentsSection(commitments)

        val upcoming = (if (dueReminders.size < DigestPolicy.MAX_LINES) {
            db.localReminderDao().due(now + prefs.alertLeadMinutes * 60_000L, DigestPolicy.MAX_LINES)
                .filter { it.dueAt > now }
        } else emptyList()).filterNot { alertState.shownOn(upcomingKey(it.id, it.dueAt), today) }
            .take((DigestPolicy.MAX_LINES - digestLines.size).coerceAtLeast(0))

        // Phase 3: commit cursors + alert bookkeeping together, then decide the alert.
        val quiet = prefs.isQuietHour(currentMinuteOfDay(now))
        val decision = DigestPolicy.evaluate(alertState, prefs, now, quiet)
        val digestBody = buildString {
            digestLines.forEach { append("${it.heading}: ${it.snippet}\n") }
            if (overflow.isNotEmpty()) append(overflow).append("\n")
            if (isNotEmpty() && upcoming.isNotEmpty()) append("\n")
            upcoming.forEach { append("Reminder: ${it.title}\n") }
            importanceSection.forEach { if (isNotEmpty()) append("\n"); append(it).append("\n") }
            commitmentsSection.forEach { if (isNotEmpty()) append("\n"); append(it).append("\n") }
        }.trim()
        val candidateAlerts = buildList {
            dueReminders.forEach { add(SweepAlert.ReminderDue(it)) }
            if (digestBody.isNotEmpty()) add(SweepAlert.Digest("UnoOne assistant", digestBody,
                hasReminderAskBack = commitments.isNotEmpty()))
        }
        val alerts = if (decision.mayAlert && canPost) candidateAlerts else emptyList()
        val digestPosted = alerts.any { it is SweepAlert.Digest }

        val nothingSuffix = if (nothingMatters) " · ${DigestPolicy.NOTHING_IMPORTANT}" else ""
        val note = when {
            !decision.mayAlert && candidateAlerts.isNotEmpty() -> "digest suppressed: ${decision.reason}; kept for the next allowed check"
            !decision.mayAlert -> "digest suppressed: ${decision.reason}"
            !canPost && candidateAlerts.isNotEmpty() -> "notifications are off for UnoOne; ${candidateAlerts.size} alert(s) kept for the next check"
            alerts.isEmpty() -> "nothing new to report$nothingSuffix"
            else -> "digest with ${alerts.size} alert(s)"
        }
        // The hourly cap counts an alert ONLY when something is actually posted (was: every
        // allowed tick, so three empty ticks muted a real arrival). Markers and shown-state
        // move only with a posted digest.
        val committedState = when {
            alerts.isEmpty() -> alertState   // includes the one-time upgrade seed, if any
            !digestPosted -> decision.newState
            else -> decision.newState.copy(
                marks = alertState.marks + DigestPolicy.MARK_CHANNELS.mapNotNull { channel ->
                    messageDao.maxEventIdForChannel(channel)?.let { channel to maxOf(it, alertState.mark(channel)) }
                },
                shown = LinkedHashMap(alertState.shown.filterValues { it == today }).apply {
                    // remove-then-put keeps insertion order = recency (newest last).
                    for (key in importanceScored.map { importanceKey(it) } +
                        commitments.map { commitmentKey(it.text) } +
                        upcoming.map { upcomingKey(it.id, it.dueAt) }) { remove(key); put(key, today) }
                },
            )
        }
        // Two-phase delivery: with deferDelivery the pre-post state is stored and the post
        // state travels in the receipt; confirmDelivered() applies it after a real post.
        val before = alertState.encode()
        val after = committedState.encode()
        val defer = deferDelivery && alerts.isNotEmpty()
        // Until the post is confirmed the in-app status must not claim a delivered digest.
        val storedNote = if (defer) "${alerts.size} alert(s) ready; waiting for the notification to be shown" else note
        commitRuntime(runtimeDao, existing, prefs, consumedMax, if (defer) before else after, storedNote,
            (existing?.sweeps ?: 0L) + 1, now)
        return SweepOutcome(alerts, note, inserted,
            if (defer) DeliveryReceipt(before, after, decision.newState.encode(), note) else null)
    }

    // The reason is deliberately NOT part of the key: a reminder that goes from "due today"
    // to "overdue" during the day is the same item and must not be pushed a second time.
    private fun importanceKey(item: MailImportanceScorer.Scored): String =
        DigestPolicy.itemKey("i", "${item.channel}|${item.heading}|${item.snippet}")
    fun commitmentKey(text: String): String = DigestPolicy.itemKey("c", text)
    private fun upcomingKey(id: String, dueAt: Long): String = DigestPolicy.itemKey("u", "$id|$dueAt")

    /**
     * Round 1 (2026-11-16): record that the owner dismissed a resurfaced commitment so the
     * sweep never brings it back. State only — it creates, edits and deletes nothing in
     * notes, memories or reminders. Returns false when the runtime row does not exist yet.
     * NOTE: no screen calls this yet; the owner-facing Dismiss control is a pending UI leg.
     */
    suspend fun dismissCommitment(db: UnoOneDatabase, commitmentText: String): Boolean = stateLock.withLock {
        val dao = db.assistantRuntimeDao()
        val row = dao.get() ?: return@withLock false
        var state = DigestPolicy.decodeAlertState(row.digestStateJson)
        // A dismiss on a not-yet-upgraded row writes the new state format, which would make
        // the next sweep skip its one-time upgrade seeding — so seed here, the same way.
        if (row.sweeps > 0L && DigestPolicy.isLegacyState(row.digestStateJson)) {
            state = state.copy(marks = DigestPolicy.MARK_CHANNELS.mapNotNull { channel ->
                db.assistantMessageDao().maxEventIdForChannel(channel)?.let { channel to it }
            }.toMap() + state.marks)
        }
        val key = commitmentKey(commitmentText)
        // Newest last; the bound forgets the OLDEST dismissal, never the one just made.
        val updated = state.copy(dismissed = LinkedHashSet(state.dismissed - key).apply { add(key) })
        dao.upsert(row.copy(digestStateJson = updated.encode()))
        true
    }

    private suspend fun commitRuntime(
        runtimeDao: com.unoone.agent.storage.dao.AssistantRuntimeDao,
        existing: AssistantRuntimeEntity?,
        prefs: AssistantPrefs,
        waCursor: Long,
        digestStateJson: String,
        note: String,
        sweeps: Long,
        now: Long,
    ) {
        runtimeDao.upsert(AssistantRuntimeEntity(
            id = RUNTIME_ID,
            waCursor = waCursor,
            prefsJson = prefs.encode(),
            digestStateJson = digestStateJson,
            lastSweepAt = now,
            sweeps = sweeps,
            lastNote = note.take(200),
        ))
    }

    fun currentMinuteOfDay(now: Long): Int {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = now
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
    }
}
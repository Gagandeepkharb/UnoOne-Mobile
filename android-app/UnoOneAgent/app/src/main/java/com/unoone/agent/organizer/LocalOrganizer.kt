package com.unoone.agent.organizer

import android.content.Context
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.LocalReminderEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

/** Typed native API; no natural-language instruction is ever executed. Production MUST pass the
 * DatabaseProvider encrypted database. The injectable DB is also a seam for in-memory DAO tests.
 */
class LocalOrganizer(context: Context, val database: UnoOneDatabase) {
    private val context = context.applicationContext
    val reminders = database.localReminderDao()
    init { ReminderRuntime.install(this.context) }

    private suspend fun <T> change(expectedGeneration: Long = GlobalTaskCancellation.generation, block: suspend (Long) -> T): T {
        val generation = expectedGeneration
        return withContext(Dispatchers.IO) {
            ReminderRuntime.mutations.withLock {
                check(AgentRuntimeGate.isEnabled() && generation == GlobalTaskCancellation.generation) { "UnoOne is disabled or this operation was stopped" }
                block(generation)
            }
        }
    }

    suspend fun save(title: String, schedule: ReminderSchedule, editing: LocalReminderEntity? = null,
        expectedGeneration: Long = GlobalTaskCancellation.generation): String = change(expectedGeneration) { generation ->
        fun checkReview() = OrganizerReviewPolicy.requireCurrent(generation)
        checkReview()
        val now = System.currentTimeMillis()
        val clean = ReminderPolicy.title(title)
        val due = schedule.first().toInstant().toEpochMilli()
        require(due > now) { "Choose a future date/time; preview includes DST adjustment" }
        val id = editing?.id ?: UUID.randomUUID().toString()
        ReminderRuntime.commitMutation(database, generation) {
        if (editing == null) {
            // Finished reminders are history, not a reason to refuse a new one: the oldest are cleared when the list is nearly full.
            if (reminders.count() >= 400) reminders.purgeFinished(now - 30L * 24 * 60 * 60 * 1000)
            if (reminders.count() >= 500) reminders.purgeFinished(now - 24L * 60 * 60 * 1000)
            require(reminders.count() < 500) { "Local limit is 500 reminders; delete old rows before adding more" }
            checkReview() // count() can suspend: stale review must not write after Stop.
            reminders.insert(LocalReminderEntity(id, clean, due, schedule.zone.id, schedule.date.toString(), schedule.time.toString(),
                schedule.recurrence.name, createdAt = now, updatedAt = now))
        } else {
            checkReview()
            check(reminders.edit(id, editing.revision, clean, due, schedule.zone.id, schedule.date.toString(), schedule.time.toString(), schedule.recurrence.name, now) == 1) { "Reminder changed; reopen Edit" }
        }
        }
        if (editing != null) runCatching { ReminderRuntime.dismiss(context, id) }
        rearmReceipt("Reminder saved locally")
    }

    data class LocalReminderReceipt(val reminderId: String, val revision: Long, val detail: String)

    /** Atomic idempotency: a crash cannot leave an unlinked reminder or create a second one.
     * Original gesture generation is REQUIRED. Dependency approval belongs to native caller. */
    suspend fun saveWorkflowStep(workflowId: String, stepId: String, title: String,
        schedule: ReminderSchedule, expectedGeneration: Long, checkActive: () -> Unit): LocalReminderReceipt = change(expectedGeneration) { generation ->
        UUID.fromString(workflowId); require(stepId.matches(Regex("[a-z_]{1,32}")))
        val clean = ReminderPolicy.title(title)
        val due = schedule.first().toInstant().toEpochMilli()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$clean|${schedule.preview()}".toByteArray()).joinToString("") { "%02x".format(it) }
        var id = ""
        var existingReceipt = false
        ReminderRuntime.commitMutation(database, generation, reviewCheck=checkActive) {
            checkActive(); OrganizerReviewPolicy.requireCurrent(generation)
            val dao = database.conversationWorkflowDao()
            // Join the reminder/link transaction: even an initial empty conversation has a
            // durable owner before the local effect. Controller already fenced its revision.
            val thread=checkNotNull(dao.owner(workflowId)) { "Missing workflow checkpoint" }
            database.conversationTurnDao().ensureThread(thread,"Reviewed local workflow",System.currentTimeMillis())
            val prior = dao.link(workflowId, stepId)
            if (prior != null) {
                check(prior.kind == "LOCAL_REMINDER" && prior.reviewDigest == digest) { "Step already saved with another review; open Organizer" }
                id = prior.receiptId
                existingReceipt = true
            } else {
                val now = System.currentTimeMillis()
                require(due > now); require(reminders.count() < 500)
                checkActive(); OrganizerReviewPolicy.requireCurrent(generation)
                id = UUID.randomUUID().toString()
                reminders.insert(LocalReminderEntity(id, clean, due, schedule.zone.id, schedule.date.toString(), schedule.time.toString(),
                    schedule.recurrence.name, createdAt = now, updatedAt = now))
                dao.insertLink(com.unoone.agent.storage.entity.WorkflowStepLinkEntity(workflowId, stepId, "LOCAL_REMINDER", id, "SAVED_LOCALLY", digest, now))
                checkActive(); OrganizerReviewPolicy.requireCurrent(generation)
            }
        }
        LocalReminderReceipt(id, 1, if(existingReceipt)
            "Previously saved linked reminder; no new write. View current state in Organizer. Delivery/completion not inferred."
            else rearmReceipt("Reminder saved locally; not delivered or completed"))
    }

    /** Done is a USER assertion, not inferred from delivery. Repeating Done advances to next future
     * occurrence; Cancel ends the entire series. Neither silently rolls overdue work into tomorrow.
     */
    suspend fun done(row: LocalReminderEntity, expectedGeneration: Long = GlobalTaskCancellation.generation): String = change(expectedGeneration) { generation ->
        val now = System.currentTimeMillis()
        // Delivery already advanced a recurring schedule. Acknowledging that delivered occurrence
        // must NOT skip tomorrow as well. An intervening edit/snooze is a new user schedule instead.
        val notified = row.notifiedAt
        val acknowledgePosted = row.recurrence != "NONE" && row.state == "READY" && row.dueAt > now &&
            notified != null && notified == row.updatedAt && (row.completedAt ?: Long.MIN_VALUE) < notified
        val next = if (acknowledgePosted) row.dueAt else ReminderPolicy.next(row.schedule(), Instant.ofEpochMilli(maxOf(now, row.dueAt)))
        ReminderRuntime.commitMutation(database, generation) {
        decide(row, if (next == null) "DONE" else "READY", next ?: row.dueAt, now,
            "User marked ${if (acknowledgePosted) "last notified" else "this"} occurrence done" + if (next != null) "; next recurring occurrence scheduled" else "")
        }
        runCatching { ReminderRuntime.dismiss(context, row.id) }
        rearmReceipt("Marked done by you")
    }

    /** Closed because the phone saw it happen (a payment message). Recorded as that — never as the owner's own Done. */
    suspend fun closedBySignal(row: LocalReminderEntity, reason: String, expectedGeneration: Long = GlobalTaskCancellation.generation): String = change(expectedGeneration) { generation ->
        val now = System.currentTimeMillis()
        // As in [done]: when this occurrence was already shown and the next one is already set, the next one is kept.
        val notified = row.notifiedAt
        val alreadyAdvanced = row.recurrence != "NONE" && row.state == "READY" && row.dueAt > now && notified != null && notified == row.updatedAt
        val next = if (alreadyAdvanced) row.dueAt else ReminderPolicy.next(row.schedule(), Instant.ofEpochMilli(maxOf(now, row.dueAt)))
        ReminderRuntime.commitMutation(database, generation) {
            decide(row, if (next == null) "DONE" else "READY", next ?: row.dueAt, row.completedAt, "Closed by UnoOne, not by you: ${reason.take(120)}")
        }
        runCatching { ReminderRuntime.dismiss(context, row.id) }
        rearmReceipt("Closed by itself")
    }

    /** Only the words change: the time, the repeat and the day it is anchored to stay exactly as they were. */
    suspend fun rename(row: LocalReminderEntity, title: String, expectedGeneration: Long = GlobalTaskCancellation.generation): String = change(expectedGeneration) { generation ->
        val clean = ReminderPolicy.title(title)
        ReminderRuntime.commitMutation(database, generation) {
            check(reminders.rename(row.id, row.revision, clean, System.currentTimeMillis()) == 1) { "Reminder changed; reopen it" }
        }
        "Reminder saved locally"
    }

    suspend fun snooze(row: LocalReminderEntity, minutes: Long = 10, expectedGeneration: Long = GlobalTaskCancellation.generation): String = change(expectedGeneration) { generation ->
        require(minutes in 1..10080) { "Snooze must be 1 minute to 7 days" }
        ReminderRuntime.commitMutation(database, generation) {
        decide(row, "READY", System.currentTimeMillis() + minutes * 60_000, row.completedAt, "Explicitly snoozed by user; recurrence anchor unchanged")
        }
        runCatching { ReminderRuntime.dismiss(context, row.id) }
        rearmReceipt("Snoozed $minutes minutes")
    }

    suspend fun cancel(row: LocalReminderEntity, expectedGeneration: Long = GlobalTaskCancellation.generation): String = change(expectedGeneration) { generation ->
        ReminderRuntime.commitMutation(database, generation) {
        decide(row, "CANCELLED", row.dueAt, row.completedAt, "User cancelled reminder / entire series")
        }
        runCatching { ReminderRuntime.dismiss(context, row.id) }
        "Cancelled locally"
    }

    suspend fun delete(row: LocalReminderEntity, expectedGeneration: Long = GlobalTaskCancellation.generation): String = change(expectedGeneration) { generation ->
        ReminderRuntime.commitMutation(database, generation) {
        check(reminders.delete(row.id, row.revision) == 1) { "Reminder changed; refresh and try again" }
        }
        runCatching { ReminderRuntime.dismiss(context, row.id) }
        "Reminder deleted locally"
    }

    suspend fun enableDelivery(expectedGeneration: Long = GlobalTaskCancellation.generation,
        deliveryGeneration: Long = ReminderRuntime.captureDeliveryGeneration()): String = change(expectedGeneration) { generation ->
        ReminderRuntime.enable(context, generation, deliveryGeneration)
        // Install durable repair work BEFORE any blocked state transitions.
        ReminderScheduler.reconcile(context, reminders)
        ReminderRuntime.commitMutation(database, generation, deliveryGeneration) {
            reminders.resumeBlocked(System.currentTimeMillis())
        }
        rearmReceipt("Delivery enabled by you; blocked reminders resumed")
    }

    private suspend fun decide(row: LocalReminderEntity, state: String, due: Long, completedAt: Long?, outcome: String) {
        check(reminders.decide(row.id, row.revision, state, due, System.currentTimeMillis(), completedAt, outcome) == 1) { "Reminder changed; refresh and try again" }
    }

    private suspend fun rearmReceipt(saved: String): String {
        if (!ReminderRuntime.optedIn(context)) return "$saved. Reminders are paused by you; resume them in Reminders to be shown."
        return try {
            ReminderScheduler.reconcile(context, reminders)
            "$saved."
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { "$saved. Scheduling unavailable; reopen Organizer to reconcile. No delivery promised." }
    }
}

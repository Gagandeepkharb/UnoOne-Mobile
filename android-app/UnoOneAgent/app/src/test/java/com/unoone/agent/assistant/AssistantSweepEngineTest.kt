package com.unoone.agent.assistant

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.AssistantRuntimeEntity
import com.unoone.agent.storage.entity.LocalReminderEntity
import com.unoone.agent.storage.entity.NotificationEventEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantSweepEngineTest {
    private lateinit var db: UnoOneDatabase
    @Before fun setUp() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), UnoOneDatabase::class.java).allowMainThreadQueries().build() }
    @After fun tearDown() { db.close() }

    private val now: Long by lazy {
        // Local-wall-clock 10:00 so minute-of-day assertions are TZ-safe (the engine itself
        // reads minute-of-day from the local Calendar).
        val cal = Calendar.getInstance()
        cal.set(2026, Calendar.MAY, 1, 10, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        cal.timeInMillis
    }

    private fun waEvent(text: String = "hello"): NotificationEventEntity =
        NotificationEventEntity(packageName = "com.whatsapp", title = "Amma", text = text, postedAt = now, receivedAt = now)

    private suspend fun seedRuntime(prefsJson: String = AssistantPrefs().encode(), digestStateJson: String = "", waCursor: Long = 0L) {
        db.assistantRuntimeDao().upsert(AssistantRuntimeEntity(
            id = "runtime", waCursor = waCursor, prefsJson = prefsJson, digestStateJson = digestStateJson))
    }

    @Test fun `first sweep drains whatsapp events commits cursor and posts one digest`() = runBlocking {
        db.notificationEventDao().insert(waEvent())
        db.notificationEventDao().insert(waEvent())
        db.notificationEventDao().insert(waEvent().copy(packageName = "com.android.systemui")) // not intake
        val waMax = db.notificationEventDao().afterId(0, WhatsAppIntake.PACKAGES, 36).last().id

        val outcome = AssistantSweepEngine.sweep(db, now)
        assertEquals(2, outcome.derivedMessages)
        assertEquals(1, outcome.alerts.size)
        val digest = outcome.alerts.single() as AssistantSweepEngine.SweepAlert.Digest
        assertEquals("UnoOne assistant", digest.heading)
        assertTrue(digest.body.contains("Amma"))
        assertTrue(outcome.note.contains("digest"))

        val runtime = db.assistantRuntimeDao().get()!!
        // The cursor commits to the last consumed WHATSAPP event id — the non-intake
        // event is outside the wa lane, so the wa cursor stops at the last wa id.
        assertEquals(waMax, runtime.waCursor)
        assertEquals(1L, runtime.sweeps)
        assertEquals(2, db.assistantMessageDao().count()) // two wa events → two rows
    }

    @Test fun `rerun over the same events is fully idempotent`() = runBlocking {
        db.notificationEventDao().insert(waEvent())
        val maxId = db.notificationEventDao().maxId()!!
        AssistantSweepEngine.sweep(db, now)
        val second = AssistantSweepEngine.sweep(db, now + 1000)
        assertEquals(0, second.derivedMessages)
        assertEquals(1, db.assistantMessageDao().count())
        assertEquals(maxId, db.assistantRuntimeDao().get()!!.waCursor)
    }

    @Test fun `burst beyond the sweep cap stays pending for the next tick`() = runBlocking {
        repeat(AssistantSweepEngine.MAX_MESSAGES_PER_SWEEP + 5) {
            db.notificationEventDao().insert(waEvent())
        }
        val first = AssistantSweepEngine.sweep(db, now)
        assertEquals(AssistantSweepEngine.MAX_MESSAGES_PER_SWEEP.toLong(), first.derivedMessages.toLong())
        val runtime = db.assistantRuntimeDao().get()!!
        // Cursor advances only to the last CONSUMED id, so the remainder re-derives next tick.
        assertEquals(AssistantSweepEngine.MAX_MESSAGES_PER_SWEEP.toLong(), runtime.waCursor)
        val second = AssistantSweepEngine.sweep(db, now + 1000)
        assertEquals(5, second.derivedMessages)
        assertEquals(AssistantSweepEngine.MAX_MESSAGES_PER_SWEEP + 5L, db.assistantRuntimeDao().get()!!.waCursor)
        assertEquals(AssistantSweepEngine.MAX_MESSAGES_PER_SWEEP + 5, db.assistantMessageDao().count())
    }

    @Test fun `disabled assistant commits an honest skip note and drains nothing`() = runBlocking {
        db.notificationEventDao().insert(waEvent())
        seedRuntime(prefsJson = AssistantPrefs(enabled = false).encode())
        val before = db.assistantRuntimeDao().get()!!
        val outcome = AssistantSweepEngine.sweep(db, now)
        assertEquals(AssistantSweepEngine.SweepOutcome.NONE.alerts, outcome.alerts)
        assertEquals(0, outcome.derivedMessages)
        assertEquals("assistant disabled; sweep skipped", outcome.note)
        val runtime = db.assistantRuntimeDao().get()!!
        assertEquals(before.waCursor, runtime.waCursor)
        assertEquals(0, db.assistantMessageDao().count())
    }

    @Test fun `quiet hours suppress every alert including due reminders`() = runBlocking {
        // Quiet window exactly covering local 10:00.
        seedRuntime(prefsJson = AssistantPrefs(quietStartMinute = 600, quietEndMinute = 660).encode())
        db.localReminderDao().insert(LocalReminderEntity(
            id = "r1", title = "call the bank", dueAt = now - 1000, zoneId = "UTC",
            anchorDate = "2026-05-01", localTime = "10:00", recurrence = "NONE", createdAt = 1, updatedAt = 1))
        val outcome = AssistantSweepEngine.sweep(db, now)
        assertTrue(outcome.alerts.isEmpty())
        assertTrue(outcome.note.contains("quiet"))
        assertEquals(600, AssistantSweepEngine.currentMinuteOfDay(now))
    }

    @Test fun `hourly cap suppresses the digest but reminders still respect the cap lane`() = runBlocking {
        seedRuntime(digestStateJson = DigestPolicy.AlertState(
            alertsThisHour = 3, hourWindowStart = now - 60_000L).encode())
        db.notificationEventDao().insert(waEvent())
        db.localReminderDao().insert(LocalReminderEntity(
            id = "r1", title = "call the bank", dueAt = now - 1000, zoneId = "UTC",
            anchorDate = "2026-05-01", localTime = "10:00", recurrence = "NONE", createdAt = 1, updatedAt = 1))
        val outcome = AssistantSweepEngine.sweep(db, now)
        assertTrue(outcome.alerts.isEmpty())
        assertTrue(outcome.note.contains("cap"))
    }

    @Test fun `due reminder surfaces as its own alert without whatsapp traffic`() = runBlocking {
        db.localReminderDao().insert(LocalReminderEntity(
            id = "r1", title = "call the bank", dueAt = now - 1000, zoneId = "UTC",
            anchorDate = "2026-05-01", localTime = "10:00", recurrence = "NONE", createdAt = 1, updatedAt = 1))
        val outcome = AssistantSweepEngine.sweep(db, now)
        // D2/D3 round: the digest ALSO fires (the outstanding reminder ranks into
        // "What matters today") — the due lane keeps its own actionable alert beside it.
        val alert = outcome.alerts
            .filterIsInstance<AssistantSweepEngine.SweepAlert.ReminderDue>()
            .single()
        assertEquals("call the bank", alert.title)
        assertTrue(outcome.alerts.any { it is AssistantSweepEngine.SweepAlert.Digest })
    }

    @Test fun `fresh store seeds defaults and an empty sweep reports honestly`() = runBlocking {
        val outcome = AssistantSweepEngine.sweep(db, now)
        assertTrue(outcome.alerts.isEmpty())
        assertEquals(0, outcome.derivedMessages)
        assertTrue(outcome.note.contains("nothing new"))
        val runtime = db.assistantRuntimeDao().get()!!
        assertEquals(1L, runtime.sweeps)
        assertEquals(now, runtime.lastSweepAt)
        assertEquals(0L, runtime.waCursor)
        // Preferences round-trip into the committed runtime row.
        assertEquals(AssistantPrefs(), AssistantPrefs.decode(runtime.prefsJson))
    }

    private fun gmailEvent(title: String, text: String) =
        NotificationEventEntity(packageName = "com.google.android.gm", title = title,
            text = text, postedAt = now, receivedAt = now)

    private suspend fun reminder(id: String, title: String, dueAt: Long) =
        db.localReminderDao().insert(LocalReminderEntity(
            id = id, title = title, dueAt = dueAt, zoneId = "UTC",
            anchorDate = "2026-05-01", localTime = "10:00", recurrence = "NONE",
            createdAt = 1, updatedAt = 1))

    // --- D2: "What matters today" ---

    @Test fun `gmail deadline arrival ranks into the what-matters-today section`() = runBlocking {
        db.notificationEventDao().insert(gmailEvent("Electricity bill", "Payment deadline is this week."))
        val outcome = AssistantSweepEngine.sweep(db, now)
        val digest = outcome.alerts.filterIsInstance<AssistantSweepEngine.SweepAlert.Digest>().single()
        assertTrue(digest.body.contains("What matters today:"))
        assertTrue(digest.body.contains("(deadline word)"))
        assertTrue(digest.body.contains("Electricity bill"))
    }

    @Test fun `nothing scoring over gmail arrival gets the honest nothing line`() = runBlocking {
        db.notificationEventDao().insert(gmailEvent("Amma", "Hi how are you doing these days"))
        val outcome = AssistantSweepEngine.sweep(db, now)
        val digest = outcome.alerts.filterIsInstance<AssistantSweepEngine.SweepAlert.Digest>().single()
        // Round 1 (2026-11-16): the nothing-line is an in-app status (runtime note shown on
        // the Notification intake screen), never part of a pushed notification.
        assertFalse(digest.body.contains(DigestPolicy.NOTHING_IMPORTANT))
        assertTrue(digest.body.contains("Amma"))
        // The next quiet check records the honest status for the in-app line.
        val quiet = AssistantSweepEngine.sweep(db, now + 15 * 60_000L)
        assertTrue(quiet.alerts.isEmpty())
        assertTrue(quiet.note.contains(DigestPolicy.NOTHING_IMPORTANT))
        assertTrue(db.assistantRuntimeDao().get()!!.lastNote.contains(DigestPolicy.NOTHING_IMPORTANT))
    }

    @Test fun `outstanding reminders rank into what matters and overdue outweighs today`() = runBlocking {
        reminder("r1", "pay the examination fee", dueAt = now - 60_000L)
        reminder("r2", "book the dentist", dueAt = now)
        val outcome = AssistantSweepEngine.sweep(db, now)
        val digest = outcome.alerts.filterIsInstance<AssistantSweepEngine.SweepAlert.Digest>().single()
        val body = digest.body
        assertTrue(body.contains("What matters today:"))
        // Overdue first, then due today — deterministic score order straight from the scorer.
        assertTrue(body.indexOf("(overdue)") < body.indexOf("(due today)"))
        // The reminder still surfaces through the existing due lane, too (no behavior lost).
        assertTrue(outcome.alerts.any { it is AssistantSweepEngine.SweepAlert.ReminderDue })
    }

    @Test fun `a sweep with no local data at all posts nothing extra`() = runBlocking {
        // Regression guard for the existing honesty: no arrivals, no reminders, no notes.
        val outcome = AssistantSweepEngine.sweep(db, now)
        assertTrue(outcome.alerts.isEmpty())
        assertTrue(outcome.note.contains("nothing new"))
    }

    // --- D3: unconfirmed commitments ---

    @Test fun `commitment from the owner's note is surfaced with a prefilled review command`() = runBlocking {
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(
            title = "Errands", content = "i will renew the insurance policy this week"))
        val outcome = AssistantSweepEngine.sweep(db, now)
        val digest = outcome.alerts.filterIsInstance<AssistantSweepEngine.SweepAlert.Digest>().single()
        assertTrue(digest.hasReminderAskBack)
        assertTrue(digest.body.contains("You wrote (nothing is set automatically):"))
        assertTrue(digest.body.contains("a note 'Errands'"))
        assertTrue(digest.body.contains("Remind me to renew the insurance policy this week"))
    }

    @Test fun `commitment already tracked by an existing reminder is not resurfaced`() = runBlocking {
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(
            title = "Fees", content = "i will pay the examination fee tomorrow"))
        reminder("r1", "pay examination fee", dueAt = now + 24 * 60L * 60_000L)
        val outcome = AssistantSweepEngine.sweep(db, now)
        val digest = outcome.alerts.filterIsInstance<AssistantSweepEngine.SweepAlert.Digest>().single()
        assertFalse(digest.hasReminderAskBack)
        assertFalse(digest.body.contains("You wrote"))
        // The commitment is still not lost locally: its reminder remains outstanding and
        // ranks through the D2 importance lane instead.
        assertTrue(digest.body.contains("pay examination fee"))
    }

    @Test fun `commitments alone can carry a digest when the phone is otherwise quiet`() = runBlocking {
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(
            title = "Errands", content = "don't forget to book the bike service"))
        val outcome = AssistantSweepEngine.sweep(db, now)
        val digest = outcome.alerts.single() as AssistantSweepEngine.SweepAlert.Digest
        assertTrue(digest.body.contains("nothing is set automatically"))
        assertTrue(digest.body.contains("Remind me to book the bike service"))
    }
}
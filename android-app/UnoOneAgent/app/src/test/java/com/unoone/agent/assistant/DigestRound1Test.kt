package com.unoone.agent.assistant

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.db.UnoOneDatabase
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

/**
 * Round 1 (2026-11-16) digest truthfulness. Each scenario below was reproduced as a defect
 * on the unmodified 0.11.0 engine by a review probe (same DB, same 15-minute steps).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DigestRound1Test {
    private lateinit var db: UnoOneDatabase
    @Before fun setUp() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), UnoOneDatabase::class.java).allowMainThreadQueries().build() }
    @After fun tearDown() { db.close() }

    private val now: Long by lazy { val c = Calendar.getInstance(); c.set(2026, Calendar.MAY, 1, 10, 0, 0); c.set(Calendar.MILLISECOND, 0); c.timeInMillis }
    private val tick = 15 * 60_000L
    private suspend fun event(pkg: String, title: String, text: String, at: Long = now) =
        db.notificationEventDao().insert(NotificationEventEntity(packageName = pkg, title = title, text = text, postedAt = at, receivedAt = at))
    private fun digest(o: AssistantSweepEngine.SweepOutcome) = o.alerts.filterIsInstance<AssistantSweepEngine.SweepAlert.Digest>().singleOrNull()

    @Test fun `one whatsapp message alerts once, not on every later tick`() = runBlocking {
        event("com.whatsapp", "Amma", "call me")
        assertTrue(digest(AssistantSweepEngine.sweep(db, now))!!.body.contains("Amma: call me"))
        for (i in 1..9) {
            val later = AssistantSweepEngine.sweep(db, now + i * tick)
            assertTrue("tick $i must not repeat the digest", later.alerts.isEmpty())
            assertTrue(later.note.contains("nothing new"))
        }
    }

    @Test fun `a new arrival after a posted digest alerts with only the new line`() = runBlocking {
        event("com.whatsapp", "Amma", "call me")
        AssistantSweepEngine.sweep(db, now)
        event("com.whatsapp", "Rahul", "running late", at = now + tick)
        val body = digest(AssistantSweepEngine.sweep(db, now + tick))!!.body
        assertTrue(body.contains("Rahul: running late"))
        assertFalse(body.contains("Amma"))
    }

    @Test fun `the nothing line is never pushed and never repeats as a notification`() = runBlocking {
        event("com.google.android.gm", "Rahul", "lunch photos attached")
        val first = AssistantSweepEngine.sweep(db, now)
        assertFalse(digest(first)!!.body.contains(DigestPolicy.NOTHING_IMPORTANT))
        for (i in 1..5) {
            val later = AssistantSweepEngine.sweep(db, now + i * tick)
            assertTrue(later.alerts.isEmpty())
            // …but the honest status is still recorded for the in-app line.
            assertTrue(later.note.contains(DigestPolicy.NOTHING_IMPORTANT))
        }
    }

    @Test fun `empty ticks do not spend the hourly cap - a real arrival still alerts`() = runBlocking {
        for (i in 0..2) assertTrue(AssistantSweepEngine.sweep(db, now + i * tick).alerts.isEmpty())
        event("com.whatsapp", "Amma", "urgent call me", at = now + 40 * 60_000L)
        val outcome = AssistantSweepEngine.sweep(db, now + 3 * tick)
        assertNotNull("was: digest suppressed: hourly cap (3/3)", digest(outcome))
        assertEquals(1, DigestPolicy.decodeAlertState(db.assistantRuntimeDao().get()!!.digestStateJson).alertsThisHour)
    }

    @Test fun `the hourly cap still limits real alerts and a capped digest is kept, not lost`() = runBlocking {
        for (i in 0..2) {
            event("com.whatsapp", "Amma", "msg $i", at = now + i * 60_000L)
            assertNotNull(digest(AssistantSweepEngine.sweep(db, now + i * 60_000L)))
        }
        event("com.whatsapp", "Amma", "fourth", at = now + 4 * 60_000L)
        val capped = AssistantSweepEngine.sweep(db, now + 4 * 60_000L)
        assertTrue(capped.alerts.isEmpty())
        assertTrue(capped.note.contains("hourly cap"))
        assertTrue(capped.note.contains("kept for the next allowed check"))
        // Next hour: the suppressed arrival surfaces (the marker did not advance while capped).
        val next = AssistantSweepEngine.sweep(db, now + 61 * 60_000L)
        assertTrue(digest(next)!!.body.contains("Amma: fourth"))
    }

    @Test fun `a digest held back by quiet hours is delivered after them`() = runBlocking {
        db.assistantRuntimeDao().upsert(com.unoone.agent.storage.entity.AssistantRuntimeEntity(
            id = "runtime", waCursor = 0L, prefsJson = AssistantPrefs(quietStartMinute = 600, quietEndMinute = 660).encode(), digestStateJson = ""))
        event("com.whatsapp", "Amma", "call me")
        assertTrue(AssistantSweepEngine.sweep(db, now).alerts.isEmpty())
        assertTrue(digest(AssistantSweepEngine.sweep(db, now + 61 * 60_000L))!!.body.contains("Amma: call me"))
    }

    @Test fun `gmail and calendar both surface beside a whatsapp flood, with an honest overflow count`() = runBlocking {
        repeat(8) { event("com.whatsapp", "Group", "chatter $it") }
        event("com.google.android.gm", "Electricity bill", "Payment deadline is this week.")
        event("com.google.android.calendar", "Team sync", "10:30 – 11:00")
        val body = digest(AssistantSweepEngine.sweep(db, now))!!.body
        assertTrue(body.contains("Electricity bill: Payment deadline"))
        assertTrue(body.contains("Team sync: 10:30"))
        assertTrue(body.contains("+5 more in Notification intake"))
    }

    @Test fun `a what-matters item surfaces once per local day, then again the next day`() = runBlocking {
        // A Gmail deadline item keeps the SAME reason on both days (72h window), so only the
        // local-day rollover can make it surface again — the test cannot pass on a reason change.
        event("com.google.android.gm", "Electricity bill", "Payment deadline is this week.")
        assertTrue(digest(AssistantSweepEngine.sweep(db, now))!!.body.contains("What matters today:"))
        assertTrue(AssistantSweepEngine.sweep(db, now + tick).alerts.isEmpty())
        assertTrue(AssistantSweepEngine.sweep(db, now + 6 * 60 * 60_000L).alerts.isEmpty())
        val tomorrow = digest(AssistantSweepEngine.sweep(db, now + 24 * 60L * 60_000L))!!
        assertTrue(tomorrow.body.contains("What matters today:"))
        assertTrue(tomorrow.body.contains("(deadline word)"))
        assertFalse("the arrival line itself must not repeat", tomorrow.body.startsWith("Electricity bill:"))
    }

    @Test fun `a reminder that turns from due today to overdue is not pushed a second time that day`() = runBlocking {
        db.localReminderDao().insert(LocalReminderEntity(id = "r1", title = "renew passport",
            dueAt = now + 3 * 60L * 60_000L, zoneId = "UTC", anchorDate = "2026-05-01", localTime = "13:00",
            recurrence = "NONE", createdAt = 1, updatedAt = 1, state = "NOTIFIED"))
        assertTrue(digest(AssistantSweepEngine.sweep(db, now))!!.body.contains("(due today)"))
        // 4h later the same reminder scores "overdue" — same item, no second push today.
        assertNull(digest(AssistantSweepEngine.sweep(db, now + 4 * 60L * 60_000L)))
    }

    @Test fun `when notifications cannot be shown nothing is recorded as delivered`() = runBlocking {
        event("com.whatsapp", "Amma", "call me")
        val held = AssistantSweepEngine.sweep(db, now, canPost = false)
        assertTrue(held.alerts.isEmpty())
        assertTrue(held.note.contains("notifications are off"))
        val state = DigestPolicy.decodeAlertState(db.assistantRuntimeDao().get()!!.digestStateJson)
        assertEquals(0, state.alertsThisHour); assertTrue(state.marks.isEmpty())
        // Once it can post, the held arrival is delivered.
        assertTrue(digest(AssistantSweepEngine.sweep(db, now + tick, canPost = true))!!.body.contains("Amma: call me"))
    }

    @Test fun `upgrade from the old engine does not re-announce stored history`() = runBlocking {
        // A phone that already swept under 0.11.0: stored rows + the legacy three-field state.
        event("com.whatsapp", "Amma", "old message 1"); event("com.whatsapp", "Rahul", "old message 2")
        AssistantSweepEngine.sweep(db, now)
        val row = db.assistantRuntimeDao().get()!!
        db.assistantRuntimeDao().upsert(row.copy(
            digestStateJson = "{\"alertsThisHour\":0,\"hourWindowStart\":0,\"lastAlertAt\":0}"))
        // First new-engine tick with nothing new: silence, not a replay of history.
        assertTrue(AssistantSweepEngine.sweep(db, now + tick).alerts.isEmpty())
        // A genuinely new arrival still alerts — alone.
        event("com.whatsapp", "Priya", "new today", at = now + 2 * tick)
        val body = digest(AssistantSweepEngine.sweep(db, now + 2 * tick))!!.body
        assertTrue(body.contains("Priya: new today")); assertFalse(body.contains("old message"))
    }

    @Test fun `an arrival in the very tick of the upgrade is still delivered`() = runBlocking {
        event("com.whatsapp", "Amma", "old")
        AssistantSweepEngine.sweep(db, now)
        val row = db.assistantRuntimeDao().get()!!
        db.assistantRuntimeDao().upsert(row.copy(digestStateJson = "{\"alertsThisHour\":0,\"hourWindowStart\":0,\"lastAlertAt\":0}"))
        event("com.whatsapp", "Priya", "arrived with the upgrade", at = now + tick)
        val body = digest(AssistantSweepEngine.sweep(db, now + tick))!!.body
        assertTrue(body.contains("Priya")); assertFalse(body.contains("Amma: old"))
    }

    @Test fun `a fresh install is not seeded - its first digest shows what is there`() = runBlocking {
        event("com.whatsapp", "Amma", "call me")
        assertTrue(digest(AssistantSweepEngine.sweep(db, now))!!.body.contains("Amma: call me"))
    }

    @Test fun `a dismissal and the markers survive later posted digests and due-reminder ticks`() = runBlocking {
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(title = "E", content = "i will call the plumber"))
        event("com.whatsapp", "Amma", "one")
        AssistantSweepEngine.sweep(db, now)
        AssistantSweepEngine.dismissCommitment(db, "i will call the plumber")
        // a tick that also carries a due-reminder alert
        db.localReminderDao().insert(LocalReminderEntity(id = "due", title = "take medicine", dueAt = now + tick - 1000,
            zoneId = "UTC", anchorDate = "2026-05-01", localTime = "10:14", recurrence = "NONE", createdAt = 1, updatedAt = 1))
        val reminderTick = AssistantSweepEngine.sweep(db, now + tick)
        assertTrue(reminderTick.alerts.any { it is AssistantSweepEngine.SweepAlert.ReminderDue })
        // a later posted digest
        event("com.whatsapp", "Rahul", "two", at = now + 2 * tick)
        val later = digest(AssistantSweepEngine.sweep(db, now + 2 * tick))!!
        assertTrue(later.body.contains("Rahul: two")); assertFalse(later.body.contains("Amma: one"))
        val state = DigestPolicy.decodeAlertState(db.assistantRuntimeDao().get()!!.digestStateJson)
        assertTrue(AssistantSweepEngine.commitmentKey("i will call the plumber") in state.dismissed)
        assertTrue(state.mark("whatsapp") > 0)
        // next day: the dismissed commitment still does not come back
        assertFalse(AssistantSweepEngine.sweep(db, now + 26 * 60L * 60_000L).alerts
            .filterIsInstance<AssistantSweepEngine.SweepAlert.Digest>().any { it.body.contains("plumber") })
    }

    @Test fun `the tracked-state bound forgets the oldest entry, never the newest`() {
        // Insertion order is shuffled relative to key order, so neither "sort ascending, keep
        // first N" nor "sort ascending, keep last N" could pass — only true recency does.
        val keys = (0 until DigestPolicy.MAX_TRACKED + 40).map { "c_%04d".format(it) }.shuffled(java.util.Random(7))
        var state = DigestPolicy.AlertState()
        for (k in keys)
            state = DigestPolicy.decodeAlertState(state.copy(
                dismissed = LinkedHashSet(state.dismissed).apply { add(k) },
                shown = LinkedHashMap(state.shown).apply { put(k, 7) }).encode())
        val newest = keys.takeLast(DigestPolicy.MAX_TRACKED).toSet()
        assertEquals(newest, state.dismissed)
        assertEquals(newest, state.shown.keys)
        assertEquals(keys.takeLast(DigestPolicy.MAX_TRACKED), state.dismissed.toList()) // order preserved too
    }

    @Test fun `two phase delivery - nothing is recorded until the post is confirmed`() = runBlocking {
        event("com.whatsapp", "Amma", "call me")
        val first = AssistantSweepEngine.sweepForDelivery(db, now, canPost = true)
        assertNotNull(digest(first)); assertNotNull(first.delivery)
        // The worker died / Android refused the post: no confirm. Next tick derives the SAME digest.
        val again = AssistantSweepEngine.sweepForDelivery(db, now + tick, canPost = true)
        assertTrue(digest(again)!!.body.contains("Amma: call me"))
        assertEquals(0, DigestPolicy.decodeAlertState(db.assistantRuntimeDao().get()!!.digestStateJson).alertsThisHour)
        // This time the post succeeds and is confirmed → recorded once, then silence.
        assertTrue(AssistantSweepEngine.confirmDelivered(db, again.delivery!!))
        val state = DigestPolicy.decodeAlertState(db.assistantRuntimeDao().get()!!.digestStateJson)
        assertEquals(1, state.alertsThisHour); assertTrue(state.mark("whatsapp") > 0)
        val quiet = AssistantSweepEngine.sweepForDelivery(db, now + 2 * tick, canPost = true)
        assertTrue(quiet.alerts.isEmpty()); assertNull(quiet.delivery)
    }

    @Test fun `if only the reminder alert could be shown the cap is counted but the digest is kept`() = runBlocking {
        event("com.whatsapp", "Amma", "call me")
        db.localReminderDao().insert(LocalReminderEntity(id = "due", title = "take medicine", dueAt = now - 1000,
            zoneId = "UTC", anchorDate = "2026-05-01", localTime = "09:59", recurrence = "NONE", createdAt = 1, updatedAt = 1))
        val first = AssistantSweepEngine.sweepForDelivery(db, now, canPost = true)
        assertTrue(first.alerts.any { it is AssistantSweepEngine.SweepAlert.ReminderDue }); assertNotNull(digest(first))
        // The digest post failed, the reminder post succeeded.
        assertTrue(AssistantSweepEngine.confirmDelivered(db, first.delivery!!, digestPosted = false))
        val row = db.assistantRuntimeDao().get()!!
        val state = DigestPolicy.decodeAlertState(row.digestStateJson)
        assertEquals(1, state.alertsThisHour); assertEquals(0L, state.mark("whatsapp"))
        assertTrue(row.lastNote.contains("kept for the next check"))
        // The digest is offered again, and repeated failures run into the hourly cap instead of looping freely.
        assertTrue(digest(AssistantSweepEngine.sweepForDelivery(db, now + tick, canPost = true))!!.body.contains("Amma: call me"))
    }

    @Test fun `the in-app status never claims a digest before it was shown`() = runBlocking {
        event("com.whatsapp", "Amma", "call me")
        val first = AssistantSweepEngine.sweepForDelivery(db, now, canPost = true)
        assertTrue(db.assistantRuntimeDao().get()!!.lastNote.contains("waiting for the notification"))
        AssistantSweepEngine.confirmDelivered(db, first.delivery!!)
        assertEquals("digest with 1 alert(s)", db.assistantRuntimeDao().get()!!.lastNote)
    }

    @Test fun `a stale delivery receipt changes nothing`() = runBlocking {
        event("com.whatsapp", "Amma", "call me")
        val first = AssistantSweepEngine.sweepForDelivery(db, now, canPost = true)
        // Something else changes the state before the confirm arrives (here: a dismissal).
        AssistantSweepEngine.dismissCommitment(db, "anything at all")
        assertFalse(AssistantSweepEngine.confirmDelivered(db, first.delivery!!))
        val state = DigestPolicy.decodeAlertState(db.assistantRuntimeDao().get()!!.digestStateJson)
        assertEquals(1, state.dismissed.size)          // the dismissal survived
        assertEquals(0, state.alertsThisHour)          // the unconfirmed delivery was not recorded
        // …so the arrival is simply offered again
        assertTrue(digest(AssistantSweepEngine.sweepForDelivery(db, now + tick, canPost = true))!!.body.contains("Amma"))
    }

    @Test fun `a dismissal made before the first new-engine sweep does not defeat upgrade seeding`() = runBlocking {
        event("com.whatsapp", "Amma", "old message")
        AssistantSweepEngine.sweep(db, now)
        val row = db.assistantRuntimeDao().get()!!
        db.assistantRuntimeDao().upsert(row.copy(digestStateJson = "{\"alertsThisHour\":0,\"hourWindowStart\":0,\"lastAlertAt\":0}"))
        assertTrue(AssistantSweepEngine.dismissCommitment(db, "i will call the plumber"))
        // History must still not be replayed as new.
        assertTrue(AssistantSweepEngine.sweep(db, now + tick).alerts.isEmpty())
    }

    @Test fun `items ranked below the cap surface once the top ones were shown`() = runBlocking {
        // Eight overdue reminders (state NOTIFIED so the due-alert lane stays out of the picture).
        for (i in 1..8) db.localReminderDao().insert(LocalReminderEntity(id = "r$i", title = "task number $i",
            dueAt = now - i * 60_000L, zoneId = "UTC", anchorDate = "2026-05-01", localTime = "09:00",
            recurrence = "NONE", createdAt = 1, updatedAt = 1, state = "NOTIFIED"))
        val firstBody = digest(AssistantSweepEngine.sweep(db, now))!!.body
        val firstShown = (1..8).filter { firstBody.contains("task number $it:") }
        assertEquals(MailImportanceScorer.MAX_ITEMS, firstShown.size)
        val secondBody = digest(AssistantSweepEngine.sweep(db, now + tick))!!.body
        val secondShown = (1..8).filter { secondBody.contains("task number $it:") }
        assertEquals(8 - MailImportanceScorer.MAX_ITEMS, secondShown.size)
        assertTrue("no item repeats", firstShown.intersect(secondShown.toSet()).isEmpty())
        assertTrue(AssistantSweepEngine.sweep(db, now + 2 * tick).alerts.isEmpty())
    }

    @Test fun `legacy detection is exact`() {
        assertTrue(DigestPolicy.isLegacyState("{\"alertsThisHour\":0,\"v\":20}"))
        assertTrue(DigestPolicy.isLegacyState("{\"alertsThisHour\":0,\"v\":1}"))
        assertFalse(DigestPolicy.isLegacyState("{\"alertsThisHour\":0,\"v\":2}"))
        assertFalse(DigestPolicy.isLegacyState(DigestPolicy.AlertState().encode()))
    }

    @Test fun `marker channels are the intake channels`() {
        assertEquals(listOf(WhatsAppIntake.CHANNEL, GoogleIntake.GMAIL, GoogleIntake.CALENDAR), DigestPolicy.MARK_CHANNELS)
        val s = DigestPolicy.AlertState(marks = DigestPolicy.MARK_CHANNELS.associateWith { 9L })
        assertEquals(s, DigestPolicy.decodeAlertState(s.encode()))
    }

    @Test fun `a commitment resurfaces at most once a day and never after dismissal`() = runBlocking {
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(
            title = "Errands", content = "don't forget to book the bike service"))
        val first = digest(AssistantSweepEngine.sweep(db, now))!!
        assertTrue(first.hasReminderAskBack)
        assertTrue(AssistantSweepEngine.sweep(db, now + tick).alerts.isEmpty())
        // next local day: once more
        assertTrue(digest(AssistantSweepEngine.sweep(db, now + 24 * 60L * 60_000L))!!.body.contains("bike service"))
        // owner dismisses → never again
        assertTrue(AssistantSweepEngine.dismissCommitment(db, "don't forget to book the bike service"))
        assertTrue(AssistantSweepEngine.sweep(db, now + 48 * 60L * 60_000L).alerts.isEmpty())
        assertTrue(AssistantSweepEngine.sweep(db, now + 72 * 60L * 60_000L).alerts.isEmpty())
        // dismissal is state only: the owner's note is untouched
        assertEquals(1, db.noteDao().recent(10).size)
    }

    @Test fun `a dismissed commitment does not take the slot of the next one`() = runBlocking {
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(title = "A", content = "i will call the plumber"))
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(title = "B", content = "i will renew the domain"))
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(title = "C", content = "i will send the invoice copy"))
        AssistantSweepEngine.sweep(db, now)
        val row = db.assistantRuntimeDao().get()!!
        val shownKeys = DigestPolicy.decodeAlertState(row.digestStateJson).shown.keys
        assertEquals(2, shownKeys.count { it.startsWith("c_") })
        for (text in listOf("i will call the plumber", "i will renew the domain", "i will send the invoice copy"))
            if (AssistantSweepEngine.commitmentKey(text) in shownKeys) AssistantSweepEngine.dismissCommitment(db, text)
        val next = digest(AssistantSweepEngine.sweep(db, now + 24 * 60L * 60_000L))!!
        assertEquals(1, Regex("• From").findAll(next.body).count())
    }

    @Test fun `dismiss before any sweep is an honest false`() = runBlocking {
        assertFalse(AssistantSweepEngine.dismissCommitment(db, "anything"))
    }

    @Test fun `alert state round trips markers shown and dismissed, and old state still decodes`() {
        val state = DigestPolicy.AlertState(2, 1000, 2000,
            marks = mapOf("whatsapp" to 41L, "gmail" to 7L),
            shown = mapOf("i_ab12" to 2026121, "c_ff" to 2026120), dismissed = setOf("c_dead", "c_beef"))
        assertEquals(state, DigestPolicy.decodeAlertState(state.encode()))
        val legacy = DigestPolicy.decodeAlertState("{\"alertsThisHour\":3,\"hourWindowStart\":55,\"lastAlertAt\":66}")
        assertEquals(DigestPolicy.AlertState(3, 55, 66), legacy)
        assertEquals(DigestPolicy.AlertState(), DigestPolicy.decodeAlertState("garbage{"))
        assertTrue(DigestPolicy.isLegacyState("{\"alertsThisHour\":3,\"hourWindowStart\":55,\"lastAlertAt\":66}"))
        assertTrue(DigestPolicy.isLegacyState(null))
        assertFalse(DigestPolicy.isLegacyState(state.encode()))
    }

    @Test fun `tracked state is bounded and rejects unsafe keys`() {
        val big = DigestPolicy.AlertState(shown = (0 until 500).associate { "i_$it" to 1 },
            dismissed = setOf("ok_1", "bad\"key", "a;b"))
        val decoded = DigestPolicy.decodeAlertState(big.encode())
        assertEquals(DigestPolicy.MAX_TRACKED, decoded.shown.size)
        assertEquals(setOf("ok_1"), decoded.dismissed)
    }

    @Test fun `status line is empty until a sweep ran and carries the note afterwards`() {
        assertEquals("", SweepStatusLine.render(null))
        assertEquals("", SweepStatusLine.render(0L to "x"))
        assertEquals("Assistant last checked at T: nothing new to report · ${DigestPolicy.NOTHING_IMPORTANT}",
            SweepStatusLine.render(5L to "nothing new to report · ${DigestPolicy.NOTHING_IMPORTANT}") { "T" })
    }
}

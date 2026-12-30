package com.unoone.agent.life

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.safety.OwnerAutonomy
import com.unoone.agent.storage.entity.LocalReminderEntity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DueReminderWorkerTest {
    private val posted = LocalReminderEntity("sample", "UnoOne beta self-test", 12000L, "Asia/Kolkata",
        "2026-12-29", "18:00", "NONE", state = "NOTIFIED", revision = 7, createdAt = 100L,
        updatedAt = 13000L, notifiedAt = 13000L)

    @Test fun onlyTheNotifiedOccurrenceCanSend() {
        fun accept(r: LocalReminderEntity?) = DueReminderWorker.matches(r, 7, 13000L, 13001L)
        assertTrue(accept(posted))
        assertFalse(accept(null))
        assertFalse(accept(posted.copy(state = "DONE")))
        assertFalse(accept(posted.copy(state = "CANCELLED")))
        assertFalse(accept(posted.copy(state = "READY")))
        assertFalse(accept(posted.copy(state = "CLAIMED")))
        assertFalse(accept(posted.copy(revision = 8)))
        assertFalse(accept(posted.copy(notifiedAt = null)))
        assertFalse(accept(posted.copy(title = "my ATM PIN is 1234")))
        assertTrue(accept(posted.copy(state = "READY", recurrence = "DAILY", dueAt = 9999999L)))
        assertFalse(DueReminderWorker.matches(posted, 7, 13000L, 1000000L))
        assertFalse(DueReminderWorker.matches(posted, 7, 13000L, 1000L))
    }

    @Test fun dailyApprovalDoesNotEnableImmediateCopiesAndChangesRevokeQueuedOnes() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        OwnerAutonomy.setSelfNumber(app, "+14155550101")
        OwnerAutonomy.setSelfUpdatesEnabled(app, true)
        assertTrue(OwnerAutonomy.selfUpdatesEnabled(app))
        assertNull(OwnerAutonomy.dueConsent(app))
        OwnerAutonomy.setDueUpdates(app, true)
        val grant = OwnerAutonomy.dueConsent(app)
        assertNotNull(grant)
        OwnerAutonomy.setSelfUpdatesEnabled(app, false)
        OwnerAutonomy.setSelfUpdatesEnabled(app, true)
        assertNull(OwnerAutonomy.dueConsent(app))
        OwnerAutonomy.setDueUpdates(app, true)
        assertNotEquals(grant, OwnerAutonomy.dueConsent(app))
        OwnerAutonomy.setSelfNumber(app, "+14155550102")
        assertNull(OwnerAutonomy.dueConsent(app))
        assertFalse(OwnerAutonomy.selfUpdatesEnabled(app))
    }

    @Test fun copyIsUniqueAndExplainsWhatLeavesThePhone() {
        assertEquals(DueReminderWorker.name("id", 7), DueReminderWorker.name("id", 7))
        assertNotEquals(DueReminderWorker.name("id", 7), DueReminderWorker.name("id", 8))
        assertEquals("Send each due reminder to my WhatsApp", DueReminderWorker.LABEL)
        assertTrue(DueReminderWorker.DISCLOSURE.contains("exact reminder title"))
        assertTrue(DueReminderWorker.DISCLOSURE.contains("Check WhatsApp for delivery"))
    }
}

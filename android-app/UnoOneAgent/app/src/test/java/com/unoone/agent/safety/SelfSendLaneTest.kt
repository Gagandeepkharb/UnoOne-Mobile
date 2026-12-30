package com.unoone.agent.safety

import com.unoone.agent.accessibilitycontrol.SelfRecipient
import com.unoone.agent.core.model.Result
import com.unoone.agent.life.selectDigestRows
import com.unoone.agent.phonecontrol.LaunchAttempt
import com.unoone.agent.storage.entity.LocalReminderEntity
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SelfSendLaneTest {
    private val number = "12025550123"
    private val draft = LaunchAttempt("com.whatsapp", prefilledText = "hello")

    @Test fun strictRecipientAndBoundApproval() {
        assertEquals(number, SelfRecipient.normalize("+1 (202) 555-0123"))
        for (bad in listOf("", "02025550123", "call $number", "++$number", "$number;9", "$number\n9",
            "١2025550123", "123456789", "1234567890123456")) assertNull(bad, SelfRecipient.normalize(bad))
        assertFalse(SelfRecipient.approved(number, number, null, true))
        assertFalse(SelfRecipient.approved(number, number, number, false))
        assertFalse(SelfRecipient.approved(number, "12025550124", number, true))
        assertFalse(SelfRecipient.approved("12025550124", number, number, true))
        assertTrue(SelfRecipient.approved("+$number", number, number, true))
    }

    @Test fun windowMustProvePackageSelfChatNumberAndExactDraft() {
        fun matches(pkg: String = "com.whatsapp", title: String = "+$number (You)",
                    subtitle: String? = "Message yourself", actual: String = "hello") =
            SelfRecipient.matchesWindow(pkg, number, title, subtitle, "hello", actual)
        assertTrue(matches())
        // 2026-12-27: WhatsApp titles the self chat with the profile name plus " (You)".
        assertTrue(matches(title = "Me (You)"))
        assertTrue(matches(title = " (You)"))
        assertFalse(matches(pkg = "com.whatsapp.fake"))
        assertFalse(matches(title = "12025550124"))
        assertFalse(matches(title = "Me"))
        assertFalse(matches(subtitle = null))
        assertFalse(matches(actual = "hello "))
    }

    @Test fun failedLaunchOrChangedDraftNeverConfirms() = runTest {
        val failure = Result.Error("launch failed")
        for (opened in listOf(failure, Result.Success(draft.copy(prefilledText = "other")))) {
            val result = SelfSendLane.dispatch("hello", { true }, { opened }, { error("reserved") }, { error("clicked") })
            assertTrue(result.isError)
            if (opened === failure) assertSame(failure, result)
        }
    }

    @Test fun rechecksApprovalAndRejectsDuplicateReservation() = runTest {
        for (limit in 0..3) {
            var checks = 0
            val result = SelfSendLane.dispatch("hello", { ++checks <= limit }, { Result.Success(draft) },
                { limit != 3 }, { error("clicked") })
            assertTrue(result.isError)
        }
        assertTrue(SelfSendLane.recent(100, 99))
        assertTrue(SelfSendLane.recent(100, 7200099))
        assertFalse(SelfSendLane.recent(100, 7200100))
    }

    @Test fun stopDuringWhatsAppLaunchCannotReserveOrPressSend() = runTest {
        val result = SelfSendLane.dispatch("hello", { true }, {
            com.unoone.agent.core.runtime.GlobalTaskCancellation.cancelAll()
            Result.Success(draft)
        }, { error("reserved after Stop") }, { error("sent after Stop") })
        assertEquals("Stopped. Check your WhatsApp draft.", (result as Result.Error).message)
    }

    @Test fun cancellationReleasesLaneAndConcurrentCallDoesNotOpenAnotherChat() = runTest {
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            SelfSendLane.dispatch("hello", { true }, { Result.Success(draft) }, { error("reserved") }, { error("clicked") })
            error("cancellation swallowed")
        }
        val concurrent = SelfSendLane.dispatch("hello", { true }, { error("opened") }, { true }, { error("clicked") })
        assertTrue(concurrent.isError)
        first.cancelAndJoin()
        val failure = Result.Error("unverified")
        assertSame(failure, SelfSendLane.dispatch("hello", { true }, { Result.Success(draft) }, { true }, { failure }))
        val success = SelfSendLane.dispatch("hello", { true }, { Result.Success(draft) }, { true }, { Result.Success(Unit) })
        assertTrue(success is Result.Success && success.data.contains("Delivery is not confirmed"))
    }

    @Test fun reminderAtNowOccursOnlyOnceAndCancelledAndBeyondWindowAreExcluded() {
        val now = LocalReminderEntity("a", "title", 100, "UTC", "", "", "NONE", createdAt = 1, updatedAt = 1)
        // Twice-daily digest: the window is 12 hours (43,200,000 ms).
        // Cutoff is now + 12 h = 43,200,100; exactly at the cutoff is inside, one ms past is out.
        val end = now.copy(id = "b", dueAt = 43_200_100)
        val rows = listOf(now, now, now.copy(id = "c", state = "CANCELLED"), end, end.copy(id = "d", dueAt = 43_200_101))
        assertEquals(listOf(now, end), selectDigestRows(rows, 100))
    }
}

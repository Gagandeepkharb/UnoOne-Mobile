package com.unoone.agent.task

import android.util.AtomicFile
import com.unoone.agent.core.task.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskJournalIntegrationTest {
    // Older builds could persist many RUNNING and QUEUED snapshots per task. Construct
    // that on-disk format directly so this exercises upgrades even after compaction changes.
    private fun fullJournal(repeatedProgress: Boolean, openOnly: Boolean = false): java.io.File {
        val file = java.io.File(Files.createTempDirectory("journal-full").toFile(), "journal")
        val rows = JSONArray()
        repeat(512) { i ->
            val group = if (repeatedProgress) 8 else 2
            val row = JSONObject().put("version", 2).put("sequence", i + 1).put("id", "old-" + i / group)
            if (i % group == 0) {
                row.put("stage", "DISPATCH_INTENT").put("step", 1).put("capability", "UI_WRITE")
            } else {
                row.put("source", "NATIVE").put("role", "command").put("priority", TaskPriority.values().first().name)
                if (!openOnly && i % group == group - 1) row.put("state", "UNVERIFIED").put("outcome", "UNVERIFIED")
                else row.put("state", "RUNNING")
            }
            val canonical = row.keys().asSequence().filter { it != "checksum" }.sorted()
                .joinToString("\n") { k -> k + "=" + JSONObject.quote(row.get(k).toString()) }
            row.put("checksum", java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray()).toHexString())
            rows.put(row)
        }
        file.writeText(rows.toString())
        return file
    }

    @Test fun fullLegacyJournalCanAcceptANewRequestWithoutForgettingAnyIntent() {
        val file = fullJournal(true)
        try {
            val store = TaskJournalStore(AtomicFile(file))
            assertEquals(64, store.recoveredTasks.size)
            store.record(TaskId("new"), ReceiptStage.PREPARED)
            val rows = TaskJournalStore.decode(file.readBytes())
            assertEquals(64, rows.count { it.optString("stage") == "DISPATCH_INTENT" })
            assertEquals(513L, rows.last().getLong("sequence"))
            val restored = TaskJournalStore(AtomicFile(file))
            assertEquals(64, restored.recoveredTasks.count { it.state == TaskState.UNVERIFIED })
            assertEquals(TaskState.NEEDS_REVIEW, restored.recoveredTasks.single { it.id.value == "new" }.state)
            assertEquals("HEALTHY", restored.health)
        } finally { file.parentFile!!.deleteRecursively() }
    }

    @Test fun fullTerminalJournalRetainsEveryReceiptAcrossVerifiedRotation() {
        val file = fullJournal(false)
        try {
            val store = TaskJournalStore(AtomicFile(file))
            store.record(TaskId("new"), ReceiptStage.PREPARED)
            val recent = TaskJournalStore.decode(file.readBytes())
            assertTrue(recent.size < 512)
            val archive = file.parentFile!!.listFiles()!!.single { it.name.startsWith("journal.completed-") }
            val old = TaskJournalStore.decode(archive.readBytes())
            assertTrue(old.isNotEmpty())
            val all = recent + old
            assertEquals((1L..513L).toList(), all.map { it.getLong("sequence") }.sorted())
            assertEquals(256, all.count { it.optString("state") == "UNVERIFIED" })
            assertEquals(256, all.count { it.optString("stage") == "DISPATCH_INTENT" })
            assertEquals("HEALTHY", TaskJournalStore(AtomicFile(file)).health)
            assertTrue(store.clearMetadataHistory { true })
            assertFalse(archive.exists())
        } finally { file.parentFile!!.deleteRecursively() }
    }

    @Test fun activeOnlyJournalFailsClosedWithoutRotatingUnfinishedWork() {
        val file = fullJournal(false, openOnly = true)
        try {
            val original = file.readBytes()
            val store = TaskJournalStore(AtomicFile(file))
            assertTrue(runCatching { store.record(TaskId("new"), ReceiptStage.PREPARED) }.isFailure)
            assertArrayEquals(original, file.readBytes())
            assertEquals("COMMIT_FAILED", store.health)
        } finally { file.parentFile!!.deleteRecursively() }
    }

    @Test fun savedReceiptsKeepTheExistingLowercaseChecksumFormat() {
        val dir = Files.createTempDirectory("journal-format").toFile()
        try {
            val file = java.io.File(dir, "journal")
            TaskJournalStore(AtomicFile(file)).record(TaskId("format"), ReceiptStage.PREPARED)
            val row = TaskJournalStore.decode(file.readBytes()).single()
            val canonical = row.keys().asSequence().filter { it != "checksum" }.sorted()
                .joinToString("\n") { key -> key + "=" + JSONObject.quote(row.get(key).toString()) }
            val expected = java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(expected, row.getString("checksum"))
            row.put("checksum", expected)
            TaskJournalStore.strictRow(row, 0L)
        } finally { dir.deleteRecursively() }
    }

    @Test fun staleRunningAndCancellingCannotOverwriteTerminalActionEvidence() {
        val dir = Files.createTempDirectory("journal-action-retention").toFile()
        try {
            val file = java.io.File(dir, "journal")
            val first = TaskJournalStore(AtomicFile(file))
            val staleCollector = TaskJournalStore(AtomicFile(file))
            val id = TaskId("action")
            first.recordSummary(TaskSummary(id, null, TaskSource.NATIVE,
                TaskState.ACTION_VERIFIED, 1, TaskOutcome.ACTION_VERIFIED))
            val terminalBytes = file.readBytes()
            for (state in listOf(TaskState.RUNNING, TaskState.CANCELLING)) {
                staleCollector.recordSummary(TaskSummary(id, null, TaskSource.NATIVE, state, 0))
                assertArrayEquals(terminalBytes, file.readBytes())
            }
            val recovered = TaskJournalStore(AtomicFile(file)).recoveredTasks.single()
            assertEquals(TaskState.ACTION_VERIFIED, recovered.state)
            assertEquals(TaskOutcome.ACTION_VERIFIED, recovered.outcome)
        } finally { dir.deleteRecursively() }
    }

    @Test fun unknownPersistedEnumRefusesRecoveryWithoutDeletingOrReplaying() {
        val dir = Files.createTempDirectory("journal-enum-retention").toFile()
        try {
            val file = java.io.File(dir, "journal")
            TaskJournalStore(AtomicFile(file)).recordSummary(TaskSummary(TaskId("future"), null,
                TaskSource.NATIVE, TaskState.RUNNING, 1))
            val row = TaskJournalStore.decode(file.readBytes()).single()
            row.put("state", "UNKNOWN_OLD_OR_FUTURE_STATE")
            val canonical = row.keys().asSequence().filter { it != "checksum" }.sorted()
                .joinToString("\n") { key -> key + "=" + JSONObject.quote(row.get(key).toString()) }
            row.put("checksum", java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) })
            file.writeText(JSONArray(listOf(row)).toString())
            val original = file.readBytes()
            val recovered = TaskJournalStore(AtomicFile(file))
            assertEquals("RECOVERY_FAILED", recovered.health)
            assertTrue(recovered.recoveredTasks.isEmpty())
            try {
                recovered.record(TaskId("not-authorized"), ReceiptStage.DISPATCH_INTENT, 1)
                fail("Unknown enums must not authorize effects")
            } catch (_: IllegalStateException) { }
            assertArrayEquals(original, file.readBytes())
        } finally { dir.deleteRecursively() }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskJournalCompactionTest {
    @Test fun thousandsOfCompletedHistoriesStayBoundedAndNeverResurrect() {
        val dir = Files.createTempDirectory("journal-whole-history").toFile()
        try {
            val file = java.io.File(dir, "journal")
            val journal = TaskJournalStore(AtomicFile(file))
            val unresolved = TaskId("unresolved")
            journal.record(unresolved, ReceiptStage.PREPARED)
            journal.record(unresolved, ReceiptStage.DISPATCH_INTENT, 1, TaskCapability.UI_WRITE)
            val external = TaskId("browser-unresolved")
            journal.recordExternalProducer(external, TaskSource.BROWSER)
            // Even a native terminal summary cannot reconcile an independent browser intent.
            journal.recordSummary(TaskSummary(external, null, TaskSource.NATIVE, TaskState.SUCCEEDED, 1, TaskOutcome.RESPONDED))
            repeat(2000) { index ->
                val id = TaskId("done-$index")
                journal.record(id, ReceiptStage.PREPARED)
                journal.recordSummary(TaskSummary(id, null, TaskSource.NATIVE, TaskState.RUNNING, 1))
                journal.record(id, ReceiptStage.DISPATCH_INTENT, 1, TaskCapability.UI_WRITE)
                journal.recordSummary(TaskSummary(id, null, TaskSource.NATIVE, TaskState.ACTION_VERIFIED, 2, TaskOutcome.ACTION_VERIFIED))
                if (index % 127 == 0) {
                    val restarted = TaskJournalStore(AtomicFile(file))
                    assertEquals("HEALTHY", restarted.health)
                    assertTrue(restarted.recoveredTasks.filter { it.id.value.startsWith("done-") }.all { it.state == TaskState.ACTION_VERIFIED })
                    assertTrue(TaskJournalStore.decode(file.readBytes()).size <= TaskJournalStore.MAX_ROWS)
                }
            }
            val rows = TaskJournalStore.decode(file.readBytes())
            assertTrue(rows.any { it.optString("id") == unresolved.value && it.optString("stage") == ReceiptStage.DISPATCH_INTENT.name })
            assertTrue(rows.any { it.optString("producer") == TaskSource.BROWSER.name })
            assertEquals(TaskState.NEEDS_REVIEW, TaskJournalStore(AtomicFile(file)).recoveredTasks.single { it.id == external }.state)
            assertEquals("HEALTHY", TaskJournalStore(AtomicFile(file)).health)
        } finally { dir.deleteRecursively() }
    }
    @Test fun failedOrCancelledDispatchEvidenceIsNeverCompactedAsSuccess() {
        val dir = Files.createTempDirectory("journal-uncertain").toFile()
        try {
            val file = java.io.File(dir, "journal"); val journal = TaskJournalStore(AtomicFile(file))
            val id = TaskId("uncertain")
            journal.record(id, ReceiptStage.DISPATCH_INTENT, 1, TaskCapability.UI_WRITE)
            journal.recordSummary(TaskSummary(id, null, TaskSource.NATIVE, TaskState.CANCELLED, 2, TaskOutcome.CANCELLED))
            repeat(600) { i -> journal.recordSummary(TaskSummary(TaskId("ok-$i"), null, TaskSource.NATIVE, TaskState.SUCCEEDED, 1, TaskOutcome.RESPONDED)) }
            assertEquals(2, TaskJournalStore.decode(file.readBytes()).count { it.getString("id") == id.value })
        } finally { dir.deleteRecursively() }
    }
}

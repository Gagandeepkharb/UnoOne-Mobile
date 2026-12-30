package com.unoone.agent.task

import android.util.AtomicFile
import com.unoone.agent.core.task.TaskId
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkflowFenceTest {
    private fun id() = UUID.randomUUID().toString()
    @Test fun intentBeforeEffectSurvivesRecreationAndClearBlocksNewIdentity() {
        val dir = Files.createTempDirectory("workflow-fence").toFile()
        try {
            val file = AtomicFile(java.io.File(dir, "journal"))
            val owner = TaskId(id()); val operation = id()
            TaskJournalStore(file).commitWorkflowIntent(owner, id(), operation, 0)
            // Simulated process loss immediately after durable intent, before invocation/callback.
            val recovered = TaskJournalStore(file)
            assertTrue(recovered.hasUncertainWorkflowEffects())
            assertTrue(recovered.clearMetadataHistory { true })
            val afterClear = TaskJournalStore(file)
            assertEquals(operation, afterClear.operationFences().single().operation)
            assertTrue(runCatching { afterClear.commitWorkflowIntent(TaskId(id()), id(), id(), 0) }.isFailure)
            assertTrue(runCatching { afterClear.commitWorkflowIntent(owner, id(), operation, 0) }.isFailure)
        } finally { dir.deleteRecursively() }
    }
    @Test fun observedFieldIsNotGoalProofNorPermissionToReplay() {
        val dir = Files.createTempDirectory("workflow-observed").toFile()
        try {
            val file = AtomicFile(java.io.File(dir, "journal")); val journal = TaskJournalStore(file)
            val owner = TaskId(id()); val operation = id()
            journal.commitWorkflowIntent(owner, id(), operation, 0)
            journal.observeWorkflowField(owner, operation)
            assertFalse(journal.hasUncertainWorkflowEffects())
            journal.clearMetadataHistory { true }
            val recreated = TaskJournalStore(file)
            assertEquals("PAGE_OBSERVED", recreated.operationFences().single().state)
            assertTrue(runCatching { recreated.commitWorkflowIntent(owner, id(), operation, 0) }.isFailure)
            assertFalse(file.baseFile.readText().contains("PROVIDER_VERIFIED"))
        } finally { dir.deleteRecursively() }
    }
    @Test fun explicitRetryRiskDecisionDoesNotReplayOldOperationOrClaimVerification() {
        val dir = Files.createTempDirectory("workflow-explicit-retry").toFile()
        try {
            val file = AtomicFile(java.io.File(dir, "journal")); val journal = TaskJournalStore(file)
            val owner = TaskId(id()); val operation = id()
            journal.commitWorkflowIntent(owner, id(), operation, 0)
            assertTrue(runCatching { journal.acknowledgeWorkflowRetry(setOf(id())) }.isFailure)
            assertTrue(journal.hasUncertainWorkflowEffects())
            journal.acknowledgeWorkflowRetry(setOf(operation))
            assertEquals("RETRY_REVIEWED", journal.operationFences().single().state)
            assertTrue(file.baseFile.readText().contains("USER_REPORTED"))
            assertTrue(runCatching { journal.commitWorkflowIntent(owner, id(), operation, 0) }.isFailure)
            journal.clearMetadataHistory { true }
            val restarted = TaskJournalStore(file)
            assertFalse(restarted.hasUncertainWorkflowEffects())
            assertEquals("RETRY_REVIEWED", restarted.operationFences().single().state)
            // A new logical operation still requires new review upstream; journal does not dispatch.
            restarted.commitWorkflowIntent(TaskId(id()), id(), id(), 0)
            assertTrue(restarted.hasUncertainWorkflowEffects())
        } finally { dir.deleteRecursively() }
    }
    @Test fun commitFaultFailsClosedAndRetainsPossiblyWrittenFence() {
        val dir = Files.createTempDirectory("workflow-commit-fault").toFile()
        try {
            val file = AtomicFile(java.io.File(dir, "journal"))
            val broken = TaskJournalStore(file) { error("simulated lost post-commit callback") }
            assertTrue(runCatching { broken.commitWorkflowIntent(TaskId(id()), id(), id(), 0) }.isFailure)
            assertEquals("COMMIT_FAILED", TaskJournalStore(file).health)
            assertTrue(TaskJournalStore.decode(file.baseFile.readBytes()).any { it.optString("fence") == "INTENT_COMMITTED" })
        } finally { dir.deleteRecursively() }
    }
}

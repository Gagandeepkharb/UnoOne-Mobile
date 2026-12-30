package com.unoone.agent.skills

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WorkflowPublicationTest {
    private fun directory(test: (File) -> Unit) {
        val root = Files.createTempDirectory("workflow-publication").toFile()
        try { test(root) } finally { root.deleteRecursively() }
    }
    @Test fun fileSyncFailureDoesNotPublish() = directory { root ->
        val target = File(root, "v1.sealed")
        assertTrue(runCatching { WorkflowPublication(syncFile = { error("fsync") }).write(target, byteArrayOf(1)) }.isFailure)
        assertFalse(target.exists()); assertTrue(root.listFiles()!!.isEmpty())
    }
    @Test fun renameFailurePreservesPreviousVersion() = directory { root ->
        val old = File(root, "v1.sealed").apply { writeBytes(byteArrayOf(9)) }
        val target = File(root, "v2.sealed")
        assertTrue(runCatching { WorkflowPublication(publish = { _, _ -> error("rename") }).write(target, byteArrayOf(1)) }.isFailure)
        assertFalse(target.exists()); assertArrayEquals(byteArrayOf(9), old.readBytes())
    }
    @Test fun directorySyncFailureIsReportedAndExactPublishedRecordNeverOverwritten() = directory { root ->
        val target = File(root, "v1.sealed")
        var synced = false
        val publication = WorkflowPublication(syncDirectory = { synced = true; error("directory fsync failed") })
        assertTrue(runCatching { publication.write(target, byteArrayOf(1, 2, 3)) }.isFailure)
        assertTrue(synced); assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
        assertTrue(runCatching { WorkflowPublication().write(target, byteArrayOf(9)) }.isFailure)
        assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
    }
    @Test fun successWaitsForParentSync() = directory { root ->
        var synced = false
        val target = File(root, "v1.sealed")
        WorkflowPublication(syncDirectory = { assertTrue(target.exists()); synced = true }).write(target, byteArrayOf(4))
        assertTrue(synced)
    }
}

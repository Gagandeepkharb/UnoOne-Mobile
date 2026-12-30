package com.unoone.agent.storage.cache

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** Real filesystem preservation tests, not a native-SQLCipher authentication claim. */
class EncryptedRecoveryCopyTest {
    @get:Rule val temporary = TemporaryFolder()
    private val suffixes = listOf("", "-wal", "-shm", "-journal")
    private fun database(): File = File(temporary.root, "db").also { db ->
        suffixes.forEachIndexed { index, suffix -> File(db.path + suffix).writeBytes(ByteArray(4096) { (index + 11).toByte() }) }
    }
    @Test fun writableProbeCannotMutateRetainedTransactionSet() {
        val db = database()
        val copy = EncryptedRecoveryCopy(db, File(temporary.root, "retained"), {})
        val snapshot = copy.create()
        for (suffix in suffixes) {
            assertArrayEquals(File(db.path + suffix).readBytes(), File(snapshot.retained.path + suffix).readBytes())
            File(snapshot.probe.path + suffix).writeText("simulated recovery modifies scratch")
        }
        copy.requireUnchanged(snapshot)
    }
    @Test fun sourceChangesOrTamperedRetainedCopyFailClosed() {
        val db = database()
        val copy = EncryptedRecoveryCopy(db, File(temporary.root, "retained"), {})
        val snapshot = copy.create()
        File(db.path + "-wal").appendText("new commit")
        try { copy.requireUnchanged(snapshot); fail() } catch (_: IllegalArgumentException) { }
        assertTrue(snapshot.retained.exists()); assertTrue(File(snapshot.retained.path + "-wal").exists())
    }
    @Test fun unsafeSidecarAndRecoveryRootNeverFollowed() {
        val db = database()
        val wal = File(db.path + "-wal")
        assertTrue(wal.delete())
        Files.createSymbolicLink(wal.toPath(), File(temporary.root, "absent").toPath())
        val root = File(temporary.root, "retained")
        try { EncryptedRecoveryCopy(db, root, {}).create(); fail() } catch (_: IllegalArgumentException) { }
        assertFalse(root.exists()); assertFalse(File(temporary.root, "absent").exists())
    }
    @Test fun fsyncFailureLeavesSourceByteIdentical() {
        val db = database()
        val before = suffixes.map { PlaintextUpgradeFiles.hash(File(db.path + it)) }
        try { EncryptedRecoveryCopy(db, File(temporary.root, "retained"), { throw java.io.IOException("disk full") }).create(); fail() }
        catch (_: java.io.IOException) { }
        assertEquals(before, suffixes.map { PlaintextUpgradeFiles.hash(File(db.path + it)) })
    }

    // ---- P4.5 bounded retention: only a fully authenticated open authorizes pruning ----

    private fun fakeAttempt(parent: File, name: String, ageMs: Long): File {
        val root = File(parent, name).also { it.mkdirs() }
        File(root, "original").also { dir -> dir.mkdirs(); File(dir, "db").writeText("attempt-state"); File(dir, "db").setReadOnly() }
        File(root, "probe").mkdirs()
        root.setLastModified(System.currentTimeMillis() - ageMs)
        return root
    }

    @Test fun pruneKeepsNewestFiveAndCurrentAttemptNeverTouched() {
        val db = database()
        val before = suffixes.map { PlaintextUpgradeFiles.hash(File(db.path + it)) }
        val retained = File(temporary.root, "retained")
        // Fakes age newest-last: older-1 oldest … older-7 newest of the fakes.
        (1..7).forEach { fakeAttempt(retained, "attempt-older-$it", it * 1_000L) }
        val copy = EncryptedRecoveryCopy(db, retained, {})
        val snapshot = copy.create() // newest attempt of all, must survive any prune
        // 8 attempts total → newest 5 survive (current + older-1..4 since older-1 is the
        // newest fake); superseded = older-5..7.
        assertEquals(3, copy.pruneSuperseded(keep = 5))
        assertTrue(!File(retained, "attempt-older-5").exists())
        assertTrue(!File(retained, "attempt-older-6").exists())
        assertTrue(!File(retained, "attempt-older-7").exists())
        assertTrue(File(retained, "attempt-older-4").exists())
        assertTrue(File(retained, "attempt-older-1").exists())
        assertTrue(File(snapshot.retained.path).exists())
        // Retained originals inside a survivor stay readable and intact.
        assertEquals("attempt-state", File(retained, "attempt-older-1/original/db").readText())
        // Live database bytes untouched by pruning.
        assertEquals(before, suffixes.map { PlaintextUpgradeFiles.hash(File(db.path + it)) })
    }

    @Test fun pruneWithFewAttemptsRemovesNothingAndHonorsKeepFloor() {
        val retained = File(temporary.root, "retained")
        fakeAttempt(retained, "attempt-a", 5_000L)
        fakeAttempt(retained, "attempt-b", 9_000L)
        val copy = EncryptedRecoveryCopy(File(temporary.root, "db").apply { createNewFile(); writeBytes(ByteArray(64)) }, retained, {})
        assertEquals(0, copy.pruneSuperseded(keep = 5))
        assertTrue(File(retained, "attempt-a").exists())
        assertTrue(File(retained, "attempt-b").exists())
        try { copy.pruneSuperseded(keep = 0); fail() } catch (_: IllegalArgumentException) { }
        assertTrue(File(retained, "attempt-a").exists())
        assertTrue(File(retained, "attempt-b").exists())
    }

    @Test fun pruneNeverTouchesNonAttemptEntriesAndSurvivesMissingParent() {
        val db = database()
        val retained = File(temporary.root, "retained")
        fakeAttempt(retained, "attempt-old", 1_000L)
        File(retained, "unrelated-dir").also { it.mkdirs(); File(it, "keep-me").writeText("data") }
        File(retained, "notes.txt").writeText("stay")
        val copy = EncryptedRecoveryCopy(db, retained, {})
        assertEquals(0, copy.pruneSuperseded(keep = 1)) // single attempt = newest-of-one
        assertTrue(File(retained, "unrelated-dir/keep-me").exists())
        assertTrue(File(retained, "notes.txt").exists())
        // Absent parent chain: prune removes nothing and throws nothing.
        val emptyParent = File(temporary.root, "elsewhere/nested")
        assertEquals(0, EncryptedRecoveryCopy(db, emptyParent, {}).pruneSuperseded())
    }
    @Test fun independentStoreNeverExpiresOnStartupOrDetach() {
        LocalStoreRetentionPolicy.Event.values().forEach { assertFalse(LocalStoreRetentionPolicy.mayAutomaticallyDelete(it)) }
    }
}

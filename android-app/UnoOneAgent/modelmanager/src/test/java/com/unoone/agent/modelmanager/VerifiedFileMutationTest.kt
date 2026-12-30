package com.unoone.agent.modelmanager

import com.unoone.agent.core.model.ModelArtifactLeases
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real bundle mutator entry points; fixture bytes and a controlled post-hash/pre-load barrier. */
class VerifiedFileMutationTest {
    private fun denied(block: () -> Unit) { try { block(); fail("mutation entered") } catch (_: IllegalStateException) {} }
    @Test fun verifiedFileCannotBeUninstalledPrunedReplacedOrModifiedWhileLoadOrRollbackRetainsIt() = runBlocking {
        val base = Files.createTempDirectory("verified-lease").toFile()
        val id = "test-${UUID.randomUUID()}"
        val store = ModelBundleStore(base)
        val descriptor = "fixture"; val identity = ModelBundleStore.sha256(descriptor.toByteArray())
        val stage = store.locked(id) { writer ->
            val root = store.stageDirectory(id, identity, writer)
            File(root, "decoder.gguf").writeText("verified bytes")
            store.seal(id, identity, descriptor, writer)
        }
        val file = File(stage.root, "decoder.gguf")
        val read = ModelArtifactLeases.read(id)
        val snapshot = ModelArtifactLeases.read(id)
        val hashFinished = CountDownLatch(1); val resumeLoad = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val pending = executor.submit {
                assertEquals(ModelBundleStore.sha256("verified bytes".toByteArray()), ModelBundleStore.sha256(file.readBytes()))
                hashFinished.countDown(); check(resumeLoad.await(5, TimeUnit.SECONDS))
                assertEquals("verified bytes", file.readText())
            }
            assertTrue(hashFinished.await(5, TimeUnit.SECONDS))
            denied { store.uninstallAll(id) }
            denied { store.pruneInactiveBundles(id) }
            denied { store.cleanupPartial(id, identity) }
            denied { store.locked(id) { file.writeText("modified bytes") } }
            denied { store.locked(id) { Files.move(File(base, "replacement").toPath(), file.toPath()) } }
            resumeLoad.countDown(); pending.get(5, TimeUnit.SECONDS)
            read.close() // old runtime's close ACK, while candidate activation is pending
            denied { store.uninstallAll(id) }
            snapshot.close() // commit or completed restore releases rollback reference
            store.uninstallAll(id)
            assertFalse(file.exists())
        } finally { resumeLoad.countDown(); read.close(); snapshot.close(); executor.shutdownNow(); base.deleteRecursively() }
    }
    @Test fun symlinkedBundleParentCannotBeUsedForWrites() {
        val base = Files.createTempDirectory("bundle-links").toFile()
        val outside = Files.createTempDirectory("outside-models").toFile()
        try {
            Files.createSymbolicLink(File(base, ".bundles-v1").toPath(), outside.toPath())
            try { ModelBundleStore(base).stageDirectory("test", "a".repeat(64)); fail() }
            catch (_: IllegalArgumentException) {}
            assertTrue(outside.listFiles().isNullOrEmpty())
        } finally { File(base, ".bundles-v1").delete(); base.deleteRecursively(); outside.deleteRecursively() }
    }
}

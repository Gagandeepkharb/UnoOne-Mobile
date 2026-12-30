package com.unoone.agent.model

import com.unoone.agent.core.modeladmission.NativeLoadReceipt
import com.unoone.agent.model.StagedActivation.Phase
import com.unoone.agent.modelmanager.ModelBundleStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.yield
import kotlinx.coroutines.cancelAndJoin
import com.unoone.agent.core.task.ProcessTaskResources
import com.unoone.agent.core.task.TaskId
import org.junit.Assert.*
import org.junit.Test

/** Real bundle store on a real filesystem; only the native runtime is faked. */
class StagedActivationTest {
    private class FakePort(
        var loadOutcomes: MutableList<StagedActivation.LoadOutcome> = mutableListOf(),
        var smokeOutcome: StagedActivation.SmokeOutcome = StagedActivation.SmokeOutcome.Passed(3)
    ) : StagedActivation.NativePort {
        var resident: String? = null
        val loads = mutableListOf<String>(); var unloads = 0; var smokes = 0
        var residentSpec = com.unoone.agent.core.model.BrainModelRegistry.defaultProfile
        val restoredSpecs = mutableListOf<com.unoone.agent.core.model.BrainModelSpec>()
        var refuseClose = false
        var throwOnSmoke = false
        var smokeHook: suspend () -> Unit = {}
        override fun snapshot() = resident?.let { StagedActivation.RuntimeSnapshot(it, residentSpec, "CPU") }
        override suspend fun restore(snapshot: StagedActivation.RuntimeSnapshot): StagedActivation.LoadOutcome {
            restoredSpecs += snapshot.spec
            residentSpec = snapshot.spec
            return load(snapshot.path)
        }
        override fun currentLoadedPath() = resident
        override suspend fun unloadCurrent(): Boolean { unloads++; if (refuseClose) return false; resident = null; return true }
        override suspend fun load(path: String): StagedActivation.LoadOutcome {
            loads += path
            val outcome = if (loadOutcomes.isEmpty()) StagedActivation.LoadOutcome.Loaded("CPU") else loadOutcomes.removeAt(0)
            if (outcome is StagedActivation.LoadOutcome.Loaded) resident = path
            return outcome
        }
        override suspend fun smoke(): StagedActivation.SmokeOutcome { smokes++; smokeHook(); if (throwOnSmoke) throw java.io.IOException("smoke IO"); return smokeOutcome }
    }
    private fun withStore(test: (File, ModelBundleStore) -> Unit) {
        val dir = Files.createTempDirectory("staged-activation").toFile()
        try { test(dir, ModelBundleStore(dir)) } finally { dir.deleteRecursively() }
    }
    private fun stage(store: ModelBundleStore, text: String): ModelBundleStore.Staged {
        val identity = ModelBundleStore.sha256(text.toByteArray())
        val dir = store.stageDirectory("gemma-4-e2b", identity)
        File(dir, "model.litertlm").writeText("$text-weights")
        return store.seal("gemma-4-e2b", identity, text)
    }
    private val resolve: (File) -> String? = { root -> File(root, "model.litertlm").takeIf { it.isFile }?.absolutePath }
    private fun run(store: ModelBundleStore, bundle: ModelBundleStore.Staged, port: FakePort, receipts: MutableList<StagedActivation.Receipt>,
        states: MutableList<StagedActivation.State> = mutableListOf(),
        activate: suspend (ModelBundleStore.Staged, ModelBundleStore.NativeLoader) -> Boolean = { s, l -> store.activate(s, l) }) =
        runBlocking { StagedActivation.run(bundle, port, resolve, { receipts += it }, activate) { states += it } }

    @Test fun downloadStagedVerifyingActiveSwitchesPointerAfterRealLoadAndSmoke() = withStore { dir, store ->
        val bundle = stage(store, "v1")
        assertNull(store.active("gemma-4-e2b"))
        val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>(); val states = mutableListOf<StagedActivation.State>()
        val state = run(store, bundle, port, receipts, states)
        assertEquals(Phase.ACTIVE, state.phase)
        assertEquals(listOf(Phase.STAGED, Phase.VERIFYING), states.take(2).map { it.phase })
        assertEquals(Phase.ACTIVE, states.last().phase)
        assertEquals(bundle.bundleId, store.active("gemma-4-e2b")!!.bundleId)
        assertEquals(listOf(File(bundle.root, "model.litertlm").absolutePath), port.loads)
        assertEquals(1, port.smokes)
        assertEquals(port.resident, File(bundle.root, "model.litertlm").absolutePath) // candidate stays resident as the active model
        assertEquals(1, receipts.size); assertEquals(NativeLoadReceipt.Outcome.PASSED, receipts[0].outcome); assertEquals(3, receipts[0].smokeTokens)
        assertTrue(File(dir, ".bundles-v1/gemma-4-e2b/active-v1").readText().contains(bundle.bundleId))
    }

    @Test fun smokeFailureKeepsOldPointerRestoresPreviousModelAndRecordsFailed() = withStore { dir, store ->
        val old = stage(store, "old"); val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        assertEquals(Phase.ACTIVE, run(store, old, port, receipts).phase)
        val oldPath = port.resident!!; val pointer = File(dir, ".bundles-v1/gemma-4-e2b/active-v1").readBytes()
        val replacement = stage(store, "new")
        port.smokeOutcome = StagedActivation.SmokeOutcome.Failed("no tokens in 45000 ms")
        val state = run(store, replacement, port, receipts)
        assertEquals(Phase.FAILED, state.phase); assertEquals(StagedActivation.RestoreOutcome.PREVIOUS_RUNTIME_RESTORED, state.restore)
        assertArrayEquals(pointer, File(dir, ".bundles-v1/gemma-4-e2b/active-v1").readBytes())
        assertEquals(old.bundleId, store.active("gemma-4-e2b")!!.bundleId)
        assertEquals(oldPath, port.resident) // previous model reloaded after candidate unload
        assertEquals(oldPath, port.loads.last())
        assertTrue(store.verify(replacement)) // staged bundle kept for an explicit retry, never deleted
        assertEquals(NativeLoadReceipt.Outcome.FAILED, receipts.last().outcome); assertTrue(receipts.last().reason.startsWith("BAD_SMOKE"))
    }

    @Test fun loadFailureAndOomRetainOldAndRecordDistinctReasons() = withStore { _, store ->
        val old = stage(store, "old"); val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        run(store, old, port, receipts)
        val replacement = stage(store, "new")
        port.loadOutcomes = mutableListOf(StagedActivation.LoadOutcome.Failed("engine init failed"))
        assertEquals(Phase.FAILED, run(store, replacement, port, receipts).phase)
        assertTrue(receipts.last().reason.startsWith("BAD_LOAD"))
        port.loadOutcomes = mutableListOf(StagedActivation.LoadOutcome.Failed("OutOfMemoryError: native alloc", outOfMemory = true))
        assertEquals(Phase.FAILED, run(store, replacement, port, receipts).phase)
        assertTrue(receipts.last().reason.startsWith("OOM"))
        assertEquals(old.bundleId, store.active("gemma-4-e2b")!!.bundleId)
        assertEquals(File(old.root, "model.litertlm").absolutePath, port.resident)
        assertEquals(3, receipts.size)
    }

    @Test fun freshAdmissionRefusalIsReportedWithoutTouchingNativeOrMintingEvidence() = withStore { _, store ->
        val bundle = stage(store, "v1"); val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        val state = run(store, bundle, port, receipts) { s, l ->
            store.activate(s, object : ModelBundleStore.NativeLoader by l { override fun freshAdmissionError() = "MEMORY_PRESSURE_NOW" })
        }
        assertEquals(Phase.FAILED, state.phase); assertTrue(state.detail.contains("Fresh native admission denied"))
        assertTrue(port.loads.isEmpty()); assertEquals(0, port.smokes); assertTrue(receipts.isEmpty())
        assertNull(store.active("gemma-4-e2b")); assertTrue(store.verify(bundle))
    }

    @Test fun missingRuntimeArtifactInBundleIsBadLoadNotActive() = withStore { _, store ->
        val identity = ModelBundleStore.sha256("odd".toByteArray())
        File(store.stageDirectory("gemma-4-e2b", identity), "README").writeText("no weights")
        val bundle = store.seal("gemma-4-e2b", identity, "odd")
        val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        assertEquals(Phase.FAILED, run(store, bundle, port, receipts).phase)
        assertTrue(port.loads.isEmpty()); assertNull(store.active("gemma-4-e2b"))
        assertTrue(receipts.single().reason.startsWith("BAD_LOAD"))
    }

    @Test fun rollbackRestoresOldSpecNotCandidateAndReportsRestoreFailure() = withStore { _, store ->
        val old = stage(store, "old"); val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        run(store, old, port, receipts)
        val oldSpec = requireNotNull(com.unoone.agent.core.model.BrainModelRegistry.byManifestId("gui-owl-1.5-4b-instruct-gguf"))
        port.residentSpec = oldSpec
        port.smokeOutcome = StagedActivation.SmokeOutcome.Failed("fixture")
        val state = run(store, stage(store, "new"), port, receipts)
        assertEquals(oldSpec, port.restoredSpecs.last())
        assertEquals(StagedActivation.RestoreOutcome.PREVIOUS_RUNTIME_RESTORED, state.restore)
        port.loadOutcomes = mutableListOf(StagedActivation.LoadOutcome.Loaded("CPU"), StagedActivation.LoadOutcome.Failed("restore OOM"))
        val failed = run(store, stage(store, "newer"), port, receipts)
        assertEquals(StagedActivation.RestoreOutcome.RESTORE_FAILED, failed.restore)
        assertEquals(old.bundleId, store.active("gemma-4-e2b")!!.bundleId)
    }

    @Test fun refusalToCloseNeverLoadsAnotherResident() = withStore { _, store ->
        val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        run(store, stage(store, "old"), port, receipts)
        port.refuseClose = true
        val loadsBefore = port.loads.size
        val state = run(store, stage(store, "new"), port, receipts)
        assertEquals(Phase.FAILED, state.phase)
        assertEquals(loadsBefore, port.loads.size)
    }

    @Test fun thrownIoStillCleansCandidateAndRestoresOldRuntime() = withStore { _, store ->
        val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        run(store, stage(store, "old"), port, receipts)
        val oldPath = port.resident
        port.throwOnSmoke = true
        val state = run(store, stage(store, "new"), port, receipts)
        assertEquals(Phase.FAILED, state.phase)
        assertEquals(StagedActivation.RestoreOutcome.PREVIOUS_RUNTIME_RESTORED, state.restore)
        assertEquals(oldPath, port.resident)
    }

    @Test fun postSmokeDenialDoesNotMintSuccessfulActivationReceipt() = withStore { _, store ->
        val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        val state = run(store, stage(store, "new"), port, receipts) { stage, loader ->
            store.activate(stage, object : ModelBundleStore.NativeLoader by loader {
                override fun freshPostLoadAdmissionError() = "MEMORY_PRESSURE_NOW"
            })
        }
        assertEquals(Phase.FAILED, state.phase)
        assertEquals("ACTIVATION_ABORTED_AFTER_SMOKE", receipts.single().reason)
        assertEquals(NativeLoadReceipt.Outcome.FAILED, receipts.single().outcome)
    }

    @Test fun transactionLeasePreventsOtherModelWorkBetweenSmokeAndCommit() = withStore { _, store ->
        runBlocking {
            val port = FakePort(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val candidate = stage(store, "lease")
            var competingEntered = false
            port.smokeHook = { entered.complete(Unit); release.await() }
            val activation = launch {
                ProcessTaskResources.model.withLease(TaskId("activation"), {}) {
                    StagedActivation.run(candidate, port, resolve, {}, { s, l -> store.activate(s, l) })
                }
            }
            entered.await()
            val competing = launch { ProcessTaskResources.model.withLease(TaskId("other-model"), {}) { competingEntered = true } }
            yield()
            assertFalse(competingEntered); assertNull(store.active("gemma-4-e2b"))
            release.complete(Unit); activation.join(); competing.join()
            assertTrue(competingEntered); assertEquals(candidate.bundleId, store.active("gemma-4-e2b")!!.bundleId)
        }
    }

    @Test fun cancellationDuringSmokeCannotCommitOrRestoreAfterStop() = withStore { _, store ->
        val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        val old = stage(store, "old"); run(store, old, port, receipts)
        runBlocking {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            port.smokeHook = { entered.complete(Unit); release.await() }
            val candidate = stage(store, "cancel")
            val states = mutableListOf<StagedActivation.State>()
            val activation = launch {
                ProcessTaskResources.model.withLease(TaskId("activation-cancel"), {}) {
                    StagedActivation.run(candidate, port, resolve, { receipts += it }, { s, l -> store.activate(s, l) }, { states += it })
                }
            }
            entered.await(); activation.cancelAndJoin()
            assertEquals(old.bundleId, store.active("gemma-4-e2b")!!.bundleId)
            assertNull(port.resident)
            assertEquals(StagedActivation.RestoreOutcome.CANCELLED_NOT_RESTORED, states.last().restore)
        }
    }

    @Test fun candidateIdentityChangeDuringSmokeCannotPromotePointer() = withStore { _, store ->
        val port = FakePort(); val receipts = mutableListOf<StagedActivation.Receipt>()
        port.smokeHook = { port.resident = "/different-model" }
        val state = run(store, stage(store, "identity"), port, receipts)
        assertEquals(Phase.FAILED, state.phase)
        assertNull(store.active("gemma-4-e2b")); assertNull(port.resident)
    }
}

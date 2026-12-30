package com.unoone.agent.model

import com.unoone.agent.core.model.BrainModelSpec
import com.unoone.agent.core.modeladmission.NativeLoadReceipt
import com.unoone.agent.modelmanager.ModelBundleStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** Single-resident activation. Disk bundle retention is not native instance retention. */
object StagedActivation {
    enum class Phase { STAGED, VERIFYING, ACTIVE, FAILED }
    enum class RestoreOutcome { NOT_NEEDED, PREVIOUS_RUNTIME_RESTORED, RESTORE_FAILED, CANCELLED_NOT_RESTORED }
    data class State(val modelId: String, val phase: Phase, val detail: String,
        val restore: RestoreOutcome = RestoreOutcome.NOT_NEEDED)
    data class RuntimeSnapshot(val path: String, val spec: BrainModelSpec, val backend: String,
        val artifactPin: java.io.Closeable? = null)
    sealed class LoadOutcome {
        data class Loaded(val backend: String) : LoadOutcome()
        data class Failed(val message: String, val outOfMemory: Boolean = false) : LoadOutcome()
    }
    sealed class SmokeOutcome {
        /** Token count is unknown unless the backend actually measures generated tokens. */
        data class Passed(val tokens: Int = 0, val detail: String = "", val probes: Int = 0) : SmokeOutcome()
        data class Failed(val message: String) : SmokeOutcome()
    }
    interface NativePort {
        fun currentLoadedPath(): String?
        fun snapshot(): RuntimeSnapshot?
        fun checkTransactionActive() {}
        fun isCandidateCurrent(path: String): Boolean = currentLoadedPath() == path
        suspend fun unloadCurrent(): Boolean
        suspend fun load(path: String): LoadOutcome
        suspend fun restore(snapshot: RuntimeSnapshot): LoadOutcome
        suspend fun smoke(): SmokeOutcome
        fun availableRamNow(): Long? = null
    }
    class Receipt(val outcome: NativeLoadReceipt.Outcome, val reason: String, val backend: String,
        val loadMs: Long, val smokeMs: Long, val smokeTokens: Int,
        val smokeProbes: Int = 0, val availableRamBytesBefore: Long? = null, val availableRamBytesAfter: Long? = null)

    /** Must run under one process model lease; never starts a detached runBlocking coroutine. */
    class Loader(private val port: NativePort, private val resolveLoadPath: (File) -> String?,
        private val record: (Receipt) -> Unit, private val onProgress: (String) -> Unit = {}) : ModelBundleStore.NativeLoader {
        override val supportsSingleResidentRollback = true
        private var previous: RuntimeSnapshot? = null
        private var candidatePath: String? = null
        private var previousUnloaded = false
        private var candidateAttempted = false
        private var finished = false
        private var pendingReceipt: Receipt? = null
        var restoreOutcome = RestoreOutcome.NOT_NEEDED
            private set
        var lastDetail = ""
            private set
        override fun freshAdmissionError(): String? { port.checkTransactionActive(); return null }
        override fun freshPostLoadAdmissionError(): String? {
            port.checkTransactionActive()
            return if (candidatePath?.let(port::isCandidateCurrent) == true) null else "Candidate identity changed before commit"
        }
        override suspend fun loadAndSmoke(candidateRoot: File): ModelBundleStore.NativeResult {
            currentCoroutineContext().ensureActive(); port.checkTransactionActive()
            previous = port.snapshot()
            check(port.currentLoadedPath() == null || previous != null) { "Resident model lacks a complete restore contract; activation refused" }
            val path = resolveLoadPath(candidateRoot)
            if (path == null) {
                lastDetail = "candidate bundle has no runtime artifact"
                pendingReceipt = Receipt(NativeLoadReceipt.Outcome.FAILED, "BAD_LOAD:missing-artifact", "", 0, 0, 0)
                return ModelBundleStore.NativeResult.BAD_LOAD
            }
            candidatePath = path
            onProgress("Unloading previous runtime; previous bundle remains on disk")
            if (!port.unloadCurrent()) {
                lastDetail = "previous runtime did not acknowledge unload; no replacement attempted"
                return ModelBundleStore.NativeResult.CANCELLED
            }
            previousUnloaded = true
            currentCoroutineContext().ensureActive(); port.checkTransactionActive()
            val before = port.availableRamNow()
            val t0 = System.nanoTime()
            candidateAttempted = true // failed/partial native loads also require close acknowledgement
            pendingReceipt = Receipt(NativeLoadReceipt.Outcome.FAILED, "LOAD_INTERRUPTED_OR_THROWN", "", 0, 0, 0,
                availableRamBytesBefore = before)
            val load = port.load(path)
            val loadMs = (System.nanoTime() - t0) / 1_000_000
            if (load is LoadOutcome.Failed) {
                lastDetail = "native load failed: ${load.message}"
                pendingReceipt = Receipt(NativeLoadReceipt.Outcome.FAILED,
                    "${if (load.outOfMemory) "OOM" else "BAD_LOAD"}:${load.message}", "", loadMs, 0, 0,
                    availableRamBytesBefore = before, availableRamBytesAfter = port.availableRamNow())
                return if (load.outOfMemory) ModelBundleStore.NativeResult.OOM else ModelBundleStore.NativeResult.BAD_LOAD
            }
            val backend = (load as LoadOutcome.Loaded).backend
            currentCoroutineContext().ensureActive(); port.checkTransactionActive()
            check(port.isCandidateCurrent(path)) { "Candidate identity changed before smoke" }
            onProgress("Bounded smoke on $backend")
            val s0 = System.nanoTime()
            pendingReceipt = Receipt(NativeLoadReceipt.Outcome.FAILED, "SMOKE_INTERRUPTED_OR_THROWN", backend, loadMs, 0, 0,
                availableRamBytesBefore = before, availableRamBytesAfter = port.availableRamNow())
            val smoke = port.smoke()
            val smokeMs = (System.nanoTime() - s0) / 1_000_000
            currentCoroutineContext().ensureActive(); port.checkTransactionActive()
            check(port.isCandidateCurrent(path)) { "Candidate identity changed during smoke" }
            return when (smoke) {
                is SmokeOutcome.Failed -> {
                    lastDetail = "smoke failed: ${smoke.message}"
                    pendingReceipt = Receipt(NativeLoadReceipt.Outcome.FAILED, "BAD_SMOKE:${smoke.message}", backend, loadMs, smokeMs, 0,
                        availableRamBytesBefore = before, availableRamBytesAfter = port.availableRamNow())
                    ModelBundleStore.NativeResult.BAD_SMOKE
                }
                is SmokeOutcome.Passed -> {
                    lastDetail = "loaded on $backend in $loadMs ms; ${smoke.probes} smoke probes in $smokeMs ms; generated tokens ${if (smoke.tokens > 0) smoke.tokens.toString() else "unmeasured"}"
                    pendingReceipt = Receipt(NativeLoadReceipt.Outcome.PASSED, "", backend, loadMs, smokeMs, smoke.tokens,
                        smoke.probes, before, port.availableRamNow())
                    ModelBundleStore.NativeResult.PASSED
                }
            }
        }
        override suspend fun commitRouting() {
            currentCoroutineContext().ensureActive(); port.checkTransactionActive()
            check(candidatePath?.let(port::isCandidateCurrent) == true) { "Candidate identity changed at commit" }
            pendingReceipt?.let(record)
            pendingReceipt = null
            finished = true
            previous?.artifactPin?.close(); previous = null
        }
        override suspend fun rollbackCandidate() {
            if (finished) return
            finished = true // idempotent even when a cleanup action fails
            val receipt = pendingReceipt
            pendingReceipt = null
            try {
                if (candidateAttempted && !port.unloadCurrent()) {
                    restoreOutcome = RestoreOutcome.RESTORE_FAILED
                    lastDetail += "; candidate close unacknowledged; previous runtime NOT restored"
                    return // never allocate a second model on uncertain residency
                }
                if (previousUnloaded && previous != null) {
                    try { currentCoroutineContext().ensureActive(); port.checkTransactionActive() }
                    catch (_: CancellationException) { restoreOutcome = RestoreOutcome.CANCELLED_NOT_RESTORED; return }
                    catch (_: IllegalStateException) { restoreOutcome = RestoreOutcome.CANCELLED_NOT_RESTORED; return }
                    onProgress("Restoring exact previous profile and path")
                    val restored = port.restore(previous!!)
                    restoreOutcome = if (restored is LoadOutcome.Loaded) RestoreOutcome.PREVIOUS_RUNTIME_RESTORED else RestoreOutcome.RESTORE_FAILED
                    if (restored is LoadOutcome.Failed) lastDetail += "; restore failed: ${restored.message}"
                }
            } catch (cancel: CancellationException) {
                restoreOutcome = RestoreOutcome.CANCELLED_NOT_RESTORED
                throw cancel
            } catch (failure: Exception) {
                restoreOutcome = RestoreOutcome.RESTORE_FAILED
                lastDetail += "; cleanup/restore failed: ${failure.message}"
            } finally {
                // Uncertain close/restore retains rollback bytes conservatively until restart.
                if (restoreOutcome != RestoreOutcome.RESTORE_FAILED) {
                    previous?.artifactPin?.close(); previous = null
                }
                // A passed smoke is not a successful activation if admission/commit subsequently failed.
                receipt?.let { r -> record(if (r.outcome == NativeLoadReceipt.Outcome.PASSED)
                    Receipt(NativeLoadReceipt.Outcome.FAILED, "ACTIVATION_ABORTED_AFTER_SMOKE", r.backend, r.loadMs, r.smokeMs,
                        r.smokeTokens, r.smokeProbes, r.availableRamBytesBefore, r.availableRamBytesAfter) else r) }
            }
        }
    }
    suspend fun run(bundle: ModelBundleStore.Staged, port: NativePort, resolveLoadPath: (File) -> String?,
        record: (Receipt) -> Unit, activate: suspend (ModelBundleStore.Staged, ModelBundleStore.NativeLoader) -> Boolean,
        onState: (State) -> Unit = {}): State {
        val id = bundle.modelId
        onState(State(id, Phase.STAGED, "Staged bundle ${bundle.bundleId}"))
        onState(State(id, Phase.VERIFYING, "Fresh admission + native load + smoke"))
        val loader = Loader(port, resolveLoadPath, record) { onState(State(id, Phase.VERIFYING, it)) }
        var committed = false
        var error = ""
        try { committed = activate(bundle, loader) }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { error = failure.message ?: "activation failed" }
        finally {
            if (!committed) loader.rollbackCandidate()
            if (!committed) onState(State(id, Phase.FAILED, "Old bundle retained on disk; ${loader.restoreOutcome}; $error ${loader.lastDetail}", loader.restoreOutcome))
        }
        return State(id, if (committed) Phase.ACTIVE else Phase.FAILED,
            if (committed) loader.lastDetail else "Old bundle retained on disk; ${loader.restoreOutcome}; $error ${loader.lastDetail}", loader.restoreOutcome).also(onState)
    }
}

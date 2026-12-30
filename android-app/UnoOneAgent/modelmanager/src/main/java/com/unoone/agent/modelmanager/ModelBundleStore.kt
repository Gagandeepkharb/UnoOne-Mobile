package com.unoone.agent.modelmanager

import com.unoone.agent.core.util.Logger
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import com.unoone.agent.core.model.ModelArtifactLeases

/** Versioned immutable bundle store. The sole commit point is active-v1's atomic rename.
 * Legacy files are read-only fallback when no pointer exists; never silently migrated or overwritten.
 * Hash-bound sealed bundles survive interruption at every phase. Recovery NEVER activates a stage.
 */
class ModelBundleStore(private val base: File) {
    class Staged internal constructor(val modelId: String, val identity: String, val bundleId: String, val root: File)
    enum class NativeResult { PASSED, BAD_LOAD, BAD_SMOKE, OOM, CANCELLED }
    /** Single-resident unload/load/checked-restore transaction. Old immutable bundle remains on disk. */
    interface NativeLoader {
        val supportsSingleResidentRollback: Boolean
        fun freshAdmissionError(): String?
        /**
         * Admission re-check used AFTER a PASSED native load + smoke. Production adapters apply
         * the post-load just-measured semantics (see [com.unoone.agent.core.modeladmission.LoadAdmission]);
         * the default keeps the pre-load semantics so host fakes need no change.
         */
        fun freshPostLoadAdmissionError(): String? = freshAdmissionError()
        suspend fun loadAndSmoke(candidateRoot: File): NativeResult
        suspend fun commitRouting()
        suspend fun rollbackCandidate()
    }
    private fun managed(file: File): File {
        val absoluteBase = base.absoluteFile
        require(!Files.isSymbolicLink(absoluteBase.toPath())) { "Symlink model root refused" }
        require(file.absolutePath.startsWith(absoluteBase.path + File.separator))
        var part: File? = file.absoluteFile
        while (part != null && part != absoluteBase) {
            require(!Files.isSymbolicLink(part.toPath())) { "Symlink model path refused" }
            part = part.parentFile
        }
        require(part == absoluteBase && file.canonicalPath.startsWith(base.canonicalPath + File.separator))
        return file
    }
    private fun modelRoot(id: String, create: Boolean = true): File {
        require(id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,159}")))
        val root = managed(File(base, ".bundles-v1/$id"))
        if (create) check(root.isDirectory || root.mkdirs())
        require(root.canonicalPath.startsWith(base.canonicalPath + File.separator))
        require(!Files.isSymbolicLink(root.toPath()))
        return root
    }
    fun <T> locked(id: String, writer: ModelArtifactLeases.Write? = null, block: (ModelArtifactLeases.Write) -> T): T =
        ModelArtifactLeases.writing(id, writer) { token ->
        val root = modelRoot(id)
        RandomAccessFile(managed(File(root, ".lock")), "rw").use { file ->
            file.channel.lock().use { block(token) }
        }
    }
    private suspend fun <T> lockedSuspending(id: String, block: suspend () -> T): T {
        // Activation only publishes a pointer; payloads remain immutable. Read reservation blocks
        // uninstall/install/prune throughout verify/load/commit/rollback, across coroutine threads.
        val reservation = ModelArtifactLeases.read(id)
        try {
        val root = modelRoot(id)
        return RandomAccessFile(managed(File(root, ".lock")), "rw").use { file ->
            file.channel.lock().use { block() }
        }
        } finally { reservation.close() }
    }
    fun stageDirectory(id: String, identity: String, writer: ModelArtifactLeases.Write? = null): File =
        ModelArtifactLeases.writing(id, writer) {
        require(identity.matches(Regex("[a-f0-9]{64}")))
        File(modelRoot(id), "partial-$identity").also {
            require(!Files.isSymbolicLink(it.toPath()))
            check(it.isDirectory || it.mkdir())
        }
    }
    fun seal(id: String, identity: String, manifest: String, writer: ModelArtifactLeases.Write? = null): Staged =
        ModelArtifactLeases.writing(id, writer) { token ->
        require(identity == sha256(manifest.toByteArray(Charsets.UTF_8))) { "Manifest identity mismatch" }
        val root = modelRoot(id)
        val stage = stageDirectory(id, identity, token)
        val manifestFile = File(stage, MANIFEST)
        // Resume after a process died before sealing: recompute rather than trust a stale receipt.
        val contents = "unoone-bundle-v1\n$identity\n${sha256(manifest.toByteArray())}\n" + inventory(stage)
        writeSync(manifestFile, contents)
        writeSync(File(stage, DESCRIPTOR), manifest)
        syncDirectory(stage)
        val bundleId = "bundle-${UUID.randomUUID()}"
        val sealed = File(root, bundleId)
        Files.move(stage.toPath(), sealed.toPath(), StandardCopyOption.ATOMIC_MOVE)
        syncDirectory(root)
        Staged(id, identity, bundleId, sealed).also { check(verify(it)) }
    }
    fun verify(stage: Staged): Boolean = runCatching {
        val root = modelRoot(stage.modelId, create = false)
        require(stage.bundleId.matches(Regex("bundle-[a-f0-9-]{36}")))
        require(stage.root.canonicalFile == File(root, stage.bundleId).canonicalFile)
        managed(stage.root); managed(File(stage.root, DESCRIPTOR)); managed(File(stage.root, MANIFEST))
        val expected = "unoone-bundle-v1\n${stage.identity}\n${sha256(File(stage.root, DESCRIPTOR).readBytes())}\n" + inventory(stage.root)
        !Files.isSymbolicLink(stage.root.toPath()) && File(stage.root, MANIFEST).readText() == expected
    }.getOrDefault(false)

    /** Caller owns the process model lease throughout load, smoke, pointer commit and rollback. */
    suspend fun activate(stage: Staged, loader: NativeLoader): Boolean = lockedSuspending(stage.modelId) {
        check(loader.supportsSingleResidentRollback) { "Transactional native loader unavailable; old bundle retained" }
        check(verify(stage)) { "Staged bundle changed" }
        var pointerCommitted = false
        try {
            val preLoadAdmissionError = loader.freshAdmissionError()
            if (preLoadAdmissionError != null) {
                // Log emissions must never abort the activation transaction (host-JVM tests do not mock android.util.Log).
                runCatching { Logger.w("ModelBundleStore: activation admission denied before load for ${stage.modelId}: $preLoadAdmissionError") }
                check(false) { "Fresh native admission denied — $preLoadAdmissionError" }
            }
            val result = loader.loadAndSmoke(stage.root)
            if (result != NativeResult.PASSED) return@lockedSuspending false
            val postLoadAdmissionError = loader.freshPostLoadAdmissionError()
            if (postLoadAdmissionError != null) {
                runCatching { Logger.w("ModelBundleStore: post-load admission denied for ${stage.modelId}: $postLoadAdmissionError") }
                check(false) { "Admission expired during load — $postLoadAdmissionError" }
            }
            check(verify(stage)) { "Bundle changed during load" }
            val root = modelRoot(stage.modelId)
            val pointer = File(root, POINTER)
            val previous = if (pointer.isFile) pointer.readBytes() else null
            val temp = File(root, "pointer-${UUID.randomUUID()}.tmp")
            writeSync(temp, "unoone-active-v1\n${stage.bundleId}\n${stage.identity}\n")
            // If routing throws, restore the previous pointer; never delete either immutable bundle.
            Files.move(temp.toPath(), pointer.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            try {
                syncDirectory(root)
                loader.commitRouting()
                pointerCommitted = true
            } catch (failure: Throwable) {
                if (previous != null) {
                    FileOutputStream(temp).use { it.write(previous); it.fd.sync() }
                    Files.move(temp.toPath(), pointer.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } else Files.deleteIfExists(pointer.toPath())
                syncDirectory(root)
                throw failure
            }
            true
        } catch (_: OutOfMemoryError) { false }
        finally { if (!pointerCommitted) loader.rollbackCandidate() }
    }
    fun active(id: String): Staged? {
        // Read-only query: a missing model dir stays missing (P4.7 — health checks and UI state
        // reads must not mint empty stub directories for every declared model id).
        val root = modelRoot(id, create = false)
        if (!root.isDirectory) return null
        val pointer = File(root, POINTER)
        if (!pointer.exists()) return null
        require(!Files.isSymbolicLink(pointer.toPath()))
        val lines = pointer.readLines()
        require(lines.size == 3 && lines[0] == "unoone-active-v1") { "Unsupported/corrupt active pointer" }
        val stage = Staged(id, lines[2], lines[1], File(root, lines[1]))
        check(verify(stage)) { "Active bundle integrity failed; no legacy fallback" }
        return stage
    }
    fun hasPointer(id: String): Boolean {
        val root = modelRoot(id, create = false)
        return root.isDirectory && File(root, POINTER).exists()
    }
    fun latestStaged(id: String, identity: String): Staged? {
        val root = modelRoot(id, create = false)
        if (!root.isDirectory) return null
        return root.listFiles().orEmpty()
            .filter { it.name.startsWith("bundle-") }.sortedByDescending { it.lastModified() }
            .map { Staged(id, identity, it.name, it) }.firstOrNull { verify(it) }
    }

    /** Explicit partial cleanup only. Never traverses legacy, sealed or active directories. */
    fun cleanupPartial(id: String, identity: String) = locked(id) {
        require(identity.matches(Regex("[a-f0-9]{64}")))
        val partial = File(modelRoot(id), "partial-$identity")
        require(!Files.isSymbolicLink(partial.toPath()))
        if (partial.exists()) {
            partial.walkBottomUp().onEnter { managed(it); true }.forEach { require(!Files.isSymbolicLink(it.toPath())); check(it.delete()) }
            syncDirectory(modelRoot(id))
        }
    }
    /** Explicit pruning of sealed-but-never-activated bundles. The active bundle (and the pointer)
     * are never touched, even when its inventory no longer verifies; partial stages are left for
     * [cleanupPartial]. Returns the removed bundle ids.
     */
    fun pruneInactiveBundles(id: String): List<String> = locked(id) {
        val root = modelRoot(id)
        val pointer = File(root, POINTER)
        val activeId = if (pointer.isFile) pointer.readLines().getOrNull(1) else null
        root.listFiles().orEmpty()
            .filter { it.name.startsWith("bundle-") && it.name != activeId && !Files.isSymbolicLink(it.toPath()) }
            .map { dir ->
                dir.walkBottomUp().onEnter { managed(it); true }.forEach { require(!Files.isSymbolicLink(it.toPath())); check(it.delete()) }
                dir.name
            }.also { if (it.isNotEmpty()) syncDirectory(root) }
    }

    /** Explicit user uninstall of EVERY version of one model id: pointer is removed first so a
     * crash mid-way leaves no pointer to a half-deleted bundle (reads fall back to legacy layout
     * only if that layout still exists). Never touches other model ids or the legacy folder.
     */
    fun uninstallAll(id: String, writer: ModelArtifactLeases.Write? = null) = locked(id, writer) {
        val root = modelRoot(id)
        Files.deleteIfExists(File(root, POINTER).toPath())
        syncDirectory(root)
        root.listFiles().orEmpty()
            .filter { (it.name.startsWith("bundle-") || it.name.startsWith("partial-")) && !Files.isSymbolicLink(it.toPath()) }
            .forEach { dir -> dir.walkBottomUp().onEnter { managed(it); true }.forEach { require(!Files.isSymbolicLink(it.toPath())); check(it.delete()) } }
        syncDirectory(root)
    }

    companion object {
        private const val MANIFEST = ".bundle-manifest-v1"
        private const val DESCRIPTOR = ".bundle-descriptor-v1.json"
        private const val POINTER = "active-v1"
        /** LiteRT-LM derived xnnpack cache artifact names (regenerable; never sealed payload). */
        private val NATIVE_CACHE_FILE = Regex(".+\\.xnnpack_cache_[0-9]+_[0-9]+")
        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private fun writeSync(file: File, contents: String) {
            require(!Files.isSymbolicLink(file.toPath()))
            FileOutputStream(file).use { it.write(contents.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        }
        private fun syncDirectory(root: File) { FileChannel.open(root.toPath(), StandardOpenOption.READ).use { it.force(true) } }
        private fun inventory(root: File): String {
            require(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
            val files = root.walkTopDown().filter { it != root }.mapNotNull { file ->
                require(!Files.isSymbolicLink(file.toPath()))
                if (file.isDirectory) return@mapNotNull null
                require(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                if (file.parentFile == root && file.name in listOf(MANIFEST, DESCRIPTOR)) return@mapNotNull null
                // Derived native caches are not sealed payload: LiteRT-LM (re)generates them at
                // first load, and before the cacheDir seam (2026-11-14 "no model" incident) it
                // wrote them into the sealed bundle itself. Inventory must ignore them or every
                // post-load verify fails ("Bundle changed during load") and the model can never
                // activate. They are still deleted by uninstallAll/pruneInactiveBundles (whole-dir
                // walks) and live outside bundles once the cacheDir seam is active.
                if (file.name.matches(NATIVE_CACHE_FILE)) return@mapNotNull null
                val path = file.relativeTo(root).invariantSeparatorsPath
                require(!path.contains('\n') && !path.contains('\t') && !path.endsWith(".part"))
                val hash = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input -> val buffer = ByteArray(65536)
                    while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) }
                }
                "$path\t${file.length()}\t${hash.digest().joinToString("") { "%02x".format(it) }}"
            }.toList().sorted()
            require(files.isNotEmpty())
            return files.joinToString("\n")
        }
    }
}

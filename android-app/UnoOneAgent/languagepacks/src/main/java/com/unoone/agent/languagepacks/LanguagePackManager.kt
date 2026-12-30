package com.unoone.agent.languagepacks

import android.content.Context
import com.unoone.agent.modelmanager.ModelInstaller
import com.unoone.agent.modelmanager.ModelManager
import com.unoone.agent.storage.dao.ModelMetadataDao

/**
 * High-level language installer built on the existing verified model installer.
 *
 * A language pack is a dependency graph, not a second archive format. Shared ASR/VAD artifacts are
 * installed once and retained while any other installed pack references them.
 */
class LanguagePackManager(
    context: Context,
    modelMetadataDao: ModelMetadataDao? = null,
    private val catalogLoader: LanguagePackCatalogLoader = LanguagePackCatalogLoader()
) {

    private val appContext = context.applicationContext
    private val modelManager = ModelManager(appContext, modelMetadataDao)

    fun catalog(): LanguagePackManifest = catalogLoader.load(appContext)

    fun find(packId: String): LanguagePackDescriptor? = catalog().find(packId)

    suspend fun state(packId: String): LanguagePackState? {
        val descriptor = find(packId) ?: return null
        if (descriptor.requiredModelIds.isEmpty()) {
            return LanguagePackState(
                descriptor = descriptor,
                installed = false,
                healthy = false,
                verified = false,
                missingModelIds = emptyList(),
                unhealthyModelIds = emptyList(),
                unverifiedModelIds = emptyList()
            )
        }

        val missing = mutableListOf<String>()
        val unhealthy = mutableListOf<String>()
        val unverified = mutableListOf<String>()

        for (modelId in descriptor.requiredModelIds) {
            val model = modelManager.findModel(modelId)
            if (model == null) {
                missing += modelId
                continue
            }
            val health = modelManager.modelHealth(modelId)
            when {
                !health.healthy && health.missing.isNotEmpty() -> missing += modelId
                !health.healthy -> unhealthy += modelId
                !health.verified -> unverified += modelId
            }
        }

        val installed = missing.isEmpty() && unhealthy.isEmpty()
        return LanguagePackState(
            descriptor = descriptor,
            installed = installed,
            healthy = installed,
            verified = installed && unverified.isEmpty(),
            missingModelIds = missing,
            unhealthyModelIds = unhealthy,
            unverifiedModelIds = unverified
        )
    }

    suspend fun states(): List<LanguagePackState> =
        catalog().packs.mapNotNull { state(it.id) }

    fun review(packId: String): ModelManager.SpeechReview = modelManager.speechReview(requireNotNull(find(packId)).requiredModelIds)
    fun approve(packId: String, identity: String, allowMetered: Boolean): Boolean =
        modelManager.approveSpeech(requireNotNull(find(packId)).requiredModelIds, identity, allowMetered)

    suspend fun install(
        packId: String,
        onProgress: ((modelId: String, percent: Int, message: String) -> Unit)? = null
    ): LanguagePackOperationResult {
        val pack = find(packId)
            ?: return LanguagePackOperationResult.Failure("Unknown language pack: $packId")
        if (!pack.downloadable) {
            return LanguagePackOperationResult.Failure(
                "${pack.displayName} is listed as ${pack.status}; no qualified downloadable models are configured."
            )
        }
        if (pack.requiredModelIds.isEmpty()) {
            return LanguagePackOperationResult.Failure("${pack.displayName} has no qualified model dependencies.")
        }

        for ((index, modelId) in pack.requiredModelIds.withIndex()) {
            val existing = modelManager.modelHealth(modelId)
            if (existing.verified) {
                onProgress?.invoke(modelId, 100, "Already installed: $modelId")
                continue
            }

            if (modelManager.stagedBundle(modelId) != null) {
                onProgress?.invoke(modelId, 100, "Verified stage retained; activation pending: $modelId")
                continue
            }
            val result = modelManager.installModel(modelId) { id, _, _, file, downloaded, total ->
                val percent = if (total > 0) {
                    (downloaded * 100 / total).toInt().coerceIn(0, 100)
                } else 0
                onProgress?.invoke(
                    id,
                    percent,
                    "${pack.displayName}: model ${index + 1}/${pack.requiredModelIds.size} · $file"
                )
            }
            if (result is ModelInstaller.InstallResult.Failure) {
                return LanguagePackOperationResult.Failure(
                    "Failed to install ${pack.displayName}: ${result.reason}"
                )
            }
        }

        val finalState = state(packId)
        return if (finalState?.healthy == true) {
            LanguagePackOperationResult.Success(
                if (finalState.verified) {
                    "${pack.displayName} installed and verified."
                } else {
                    "${pack.displayName} installed, but one or more artifacts are not hash-verified."
                }
            )
        } else {
            LanguagePackOperationResult.Staged("${pack.displayName} files staged, NOT installed/active. Activate to run native speech checks; previous files retained.")
        }
    }

    suspend fun uninstall(packId: String): LanguagePackOperationResult {
        val pack = find(packId) ?: return LanguagePackOperationResult.Failure("Unknown language pack: $packId")
        // No native drain proof exists for pack deletion yet. Retain even apparently inactive
        // dependencies: VoiceService and queued decoders can still reference them.
        return LanguagePackOperationResult.Failure("${pack.displayName} retained: lifecycle-safe speech removal is not yet available.")
    }
}

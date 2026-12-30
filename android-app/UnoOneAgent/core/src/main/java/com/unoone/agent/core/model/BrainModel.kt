package com.unoone.agent.core.model

/**
 * Selectable on-device planning profiles.
 *
 * Owner decision 2026-10-24: only Gemma 4 E2B (default) and GUI-Owl 1.5 4B remain. The E4B,
 * Qwen3.5-2B MNN and both LFM2.5 text profiles were removed from the catalog and runtime; a
 * persisted selection of a removed profile now resolves to the E2B default (the former
 * "never silently migrated" E4B guarantee no longer applies because the profile no longer ships).
 */
enum class BrainModelId { GEMMA_4_E2B, GUI_OWL_1_5_4B_INSTRUCT }

/** Model family used by prompt construction. */
enum class ModelFamily { GEMMA_4, GUI_OWL_1_5 }

/** Runtime format; never dispatch an MNN config to LiteRT-LM. */
enum class BrainRuntime { LITERT_LM, LLAMA_CPP }

/**
 * What a planning profile can do. Every gate in the app asks for a capability, never for a model
 * name, so a new brain plugs in by declaring what it supports.
 *
 * - [CHAT]: free-form conversational answers.
 * - [TOOL_PLANNING]: generic single-tool planning over the canonical registry.
 * - [DRAFTING]: bounded draft-text preparation (never sending).
 * - [VISION]: accepts an approved captured image and answers about it.
 * - [DEVICE_CONTROL]: runs the dedicated screen-session protocol (bounded native navigation).
 */
enum class BrainCapability { CHAT, TOOL_PLANNING, DRAFTING, VISION, DEVICE_CONTROL }

/** Hardware backend preference. LiteRT-LM backend mapping lives in `:localbrain`. */
enum class BackendPreference { GPU_FIRST, CPU_ONLY, ANY }

/** Developer qualification override. AUTO uses only a recorded-qualified backend. */
enum class BackendQualificationChoice { AUTO, CPU, GPU }

/**
 * Authoritative specification of the UnoOne planning brain.
 *
 * Integrity, performance and device support are deliberately not inferred from a download URL.
 * `isDeviceVerified` may only become true after the physical-device matrix is completed and the
 * result is committed to the repository.
 */
data class BrainModelSpec(
    val id: BrainModelId,
    val manifestId: String,
    val displayName: String,
    val modelFamily: ModelFamily,
    val modelFolder: String,
    val fileName: String,
    val fileExtension: String,
    val preferredBackend: BackendPreference,
    val minimumRamMb: Int,
    val recommendedRamMb: Int,
    val maximumContextTokens: Int,
    val defaultContextTokens: Int,
    val supportsNativeSystemRole: Boolean,
    val isLegacy: Boolean,
    val isDeviceVerified: Boolean,
    val experimentalLabel: String?,
    val description: String,
    val runtime: BrainRuntime = BrainRuntime.LITERT_LM,
    val supportsBrowserProtocol: Boolean = true,
    /**
     * Declared behaviour; gates read this instead of the profile id. Never inferred from text
     * generation support. The default is the generic text-planner surface.
     */
    val capabilities: Set<BrainCapability> =
        setOf(BrainCapability.CHAT, BrainCapability.TOOL_PLANNING, BrainCapability.DRAFTING)
) {
    fun supports(capability: BrainCapability): Boolean = capability in capabilities

    /** Kept for older call sites: planning is a capability, not a model-name check. */
    val supportsToolPlanning: Boolean get() = supports(BrainCapability.TOOL_PLANNING)
}

/** Single source of truth for the selectable Gemma 4 runtime contracts. */
object BrainModelRegistry {

    // RAM/context values are conservative application policy, not device qualification claims.
    val GEMMA_4_E2B: BrainModelSpec = BrainModelSpec(
        id = BrainModelId.GEMMA_4_E2B,
        manifestId = "gemma-4-e2b",
        displayName = "Gemma 4 E2B",
        modelFamily = ModelFamily.GEMMA_4,
        modelFolder = "brain/gemma-4-e2b",
        fileName = "gemma-4-E2B-it.litertlm",
        fileExtension = ".litertlm",
        // AUTO stays on the conservative CPU baseline until device/hash/build qualification records
        // prove another backend meets the same strict accuracy and stability gates.
        preferredBackend = BackendPreference.ANY,
        minimumRamMb = 8_192,
        recommendedRamMb = 12_288,
        maximumContextTokens = 32_768,
        // Accuracy does not require wasting the full theoretical context window on a phone. Start
        // with the same bounded context used by published mobile measurements; device qualification
        // may raise this only after memory, latency and thermal evidence is recorded.
        defaultContextTokens = 2_048,
        supportsNativeSystemRole = true,
        isLegacy = false,
        isDeviceVerified = false,
        experimentalLabel = "Xiaomi 14 qualification required",
        description = "UnoOne's retained accuracy-first local planning brain. Common phone actions remain deterministic; Gemma 4 E2B handles conversation, ambiguity and bounded agent planning through LiteRT-LM with schema validation, safety checks and execution verification.",
        capabilities = setOf(BrainCapability.CHAT, BrainCapability.TOOL_PLANNING, BrainCapability.DRAFTING)
    )

    val GUI_OWL_1_5_4B_INSTRUCT = BrainModelSpec(
        id = BrainModelId.GUI_OWL_1_5_4B_INSTRUCT,
        manifestId = GuiOwlArtifact.MANIFEST_ID,
        displayName = "GUI-Owl 1.5 4B Instruct (EXPERIMENTAL)",
        modelFamily = ModelFamily.GUI_OWL_1_5,
        modelFolder = GuiOwlArtifact.FOLDER,
        fileName = GuiOwlArtifact.DECODER,
        fileExtension = ".gguf",
        preferredBackend = BackendPreference.CPU_ONLY,
        minimumRamMb = 8_192, recommendedRamMb = 8_192,
        maximumContextTokens = 2_048, defaultContextTokens = 2_048,
        supportsNativeSystemRole = true, isLegacy = false, isDeviceVerified = false,
        experimentalLabel = "EXPERIMENTAL — phone qualification pending",
        description = "Third-party Q4_K_M GGUF plus required Q8_0 projector. 8 GB device RAM is conservative policy, not measured suitability. Load admission also reserves model + KV/vision/runtime overhead. Browser DOM protocol unsupported; no fallback. " + GuiOwlArtifact.PROVENANCE_DISCLOSURE,
        runtime = BrainRuntime.LLAMA_CPP, supportsBrowserProtocol = false,
        // Screen-session brain: it answers about approved images and runs device control, but it
        // does not expose generic chat, tool planning or drafting.
        capabilities = setOf(BrainCapability.VISION, BrainCapability.DEVICE_CONTROL)
    )

    val all: List<BrainModelSpec> = listOf(GEMMA_4_E2B, GUI_OWL_1_5_4B_INSTRUCT)
    val defaultProfile: BrainModelSpec = GEMMA_4_E2B

    fun byId(id: BrainModelId): BrainModelSpec = all.first { it.id == id }

    fun byManifestId(manifestId: String): BrainModelSpec? =
        all.firstOrNull { it.manifestId == manifestId }

    fun byFolder(folder: String): BrainModelSpec? =
        all.firstOrNull { it.modelFolder == folder }

    /** New/unknown/removed selections use E2B; the user can switch to Owl from the model picker. */
    fun resolveOrDefault(manifestId: String?): BrainModelSpec =
        manifestId?.let(::byManifestId) ?: defaultProfile
}
package com.unoone.agent.core.model

import org.junit.Assert.*
import org.junit.Test

class BrainModelRegistryTest {
    @Test fun `catalog holds only E2B and GUI-Owl and removed ids resolve to the E2B default`() {
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainModelRegistry.resolveOrDefault(null))
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainModelRegistry.resolveOrDefault("unknown"))
        // Removed catalog entries (owner decision 2026-10-24) must not resurrect a profile.
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainModelRegistry.resolveOrDefault("gemma-4-e4b"))
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainModelRegistry.resolveOrDefault("qwen3.5-2b-mnn"))
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainModelRegistry.resolveOrDefault("lfm2.5-1.2b-instruct-gguf"))
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainModelRegistry.resolveOrDefault("lfm2.5-2.6b-text-gguf"))
        assertEquals(2, BrainModelRegistry.all.size)
        assertEquals(setOf("gemma-4-e2b", GuiOwlArtifact.MANIFEST_ID), BrainModelRegistry.all.map { it.manifestId }.toSet())
        BrainModelRegistry.all.forEach {
            assertEquals(it, BrainModelRegistry.byId(it.id))
            assertEquals(it, BrainModelRegistry.byFolder(it.modelFolder))
            assertEquals(it, BrainModelRegistry.byManifestId(it.manifestId))
            assertFalse(it.isDeviceVerified)
            assertFalse(it.isLegacy)
            if (it.runtime != BrainRuntime.LITERT_LM) return@forEach
            assertEquals(2048, E4bRuntimeBudgets.phone(it).contextTokens)
            assertEquals(96, E4bRuntimeBudgets.chat(it).outputTokens)
            assertEquals(384, E4bRuntimeBudgets.pageAgent(it).outputTokens)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `E2B cannot silently increase unqualified mobile context`() {
        E4bRuntimeBudgets.phone(BrainModelRegistry.GEMMA_4_E2B.copy(defaultContextTokens = 4096))
    }
}
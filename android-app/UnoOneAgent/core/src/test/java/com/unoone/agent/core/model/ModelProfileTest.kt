package com.unoone.agent.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM unit tests for [ModelProfile] and [ModelProfiles].
 *
 * The Medium/E4B tier was removed (owner decision 2026-10-24): LITE is the only profile and
 * every lookup — including the chat/vision GUI-Owl brain, which never plans tools — falls
 * back to it.
 */
class ModelProfileTest {

    @Test
    fun liteProfile_hasCorrectLimits() {
        val lite = ModelProfiles.LITE
        assertEquals("GEMMA_4_E2B", lite.id)
        assertEquals("Lite", lite.displayName)
        assertEquals(3, lite.maxCandidateTools)
        assertEquals(2, lite.maxAgentSteps)
        assertEquals(0, lite.maxBrowserSteps)
        assertEquals(1, lite.maxRepairAttempts)
        assertEquals(0.1f, lite.actionTemperature, 0.001f)
        assertEquals(0.3f, lite.chatTemperature, 0.001f)
        assertEquals(2_048, lite.contextTokens)
        assertEquals("simple", lite.complexityThreshold)
    }

    @Test
    fun lite_contextTokensMatchTheDefaultSpec() {
        assertEquals(BrainModelRegistry.GEMMA_4_E2B.defaultContextTokens, ModelProfiles.LITE.contextTokens)
    }

    @Test
    fun forId_byEnum_returnsCorrectProfile() {
        assertEquals(ModelProfiles.LITE, ModelProfiles.forId(BrainModelId.GEMMA_4_E2B))
        // GUI-Owl is chat/vision-only (supportsToolPlanning = false); it never gets its own
        // planning profile and falls back to Lite.
        assertEquals(ModelProfiles.LITE, ModelProfiles.forId(BrainModelId.GUI_OWL_1_5_4B_INSTRUCT))
    }

    @Test
    fun forId_byString_returnsCorrectProfile() {
        assertEquals(ModelProfiles.LITE, ModelProfiles.forId("GEMMA_4_E2B"))
        assertEquals(ModelProfiles.LITE, ModelProfiles.forId("GUI_OWL_1_5_4B_INSTRUCT"))
    }

    @Test
    fun forId_unknownOrRemovedString_fallsBackToLite() {
        assertEquals(ModelProfiles.LITE, ModelProfiles.forId("UNKNOWN"))
        assertEquals(ModelProfiles.LITE, ModelProfiles.forId("gemma-4-e2b"))
        assertEquals(ModelProfiles.LITE, ModelProfiles.forId("GEMMA_4_E4B"))
    }

    @Test
    fun forId_emptyString_fallsBackToLite() {
        assertEquals(ModelProfiles.LITE, ModelProfiles.forId(""))
    }

    @Test
    fun lite_forbidsBrowserSteps() {
        assertEquals(0, ModelProfiles.LITE.maxBrowserSteps)
    }
}
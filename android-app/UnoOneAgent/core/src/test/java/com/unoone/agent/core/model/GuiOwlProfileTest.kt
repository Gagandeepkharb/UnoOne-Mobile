package com.unoone.agent.core.model

import org.junit.Assert.*
import org.junit.Test

class GuiOwlProfileTest {
    @Test fun identityConsentAndPreservation() {
        val owl = BrainModelRegistry.GUI_OWL_1_5_4B_INSTRUCT
        assertEquals(BrainRuntime.LLAMA_CPP, owl.runtime)
        assertEquals(ModelFamily.GUI_OWL_1_5, owl.modelFamily)
        assertFalse(owl.supportsBrowserProtocol)
        assertFalse(owl.isDeviceVerified)
        assertEquals(BrainExperimentalConsent.GUI_OWL, owl.experimentalConsent())
        // Owl is the only consented brain; E2B (and any future catalog entry) needs none.
        assertEquals(BrainExperimentalConsent.NONE, BrainModelRegistry.GEMMA_4_E2B.experimentalConsent())
        assertEquals(
            setOf(BrainExperimentalConsent.GUI_OWL, BrainExperimentalConsent.NONE),
            BrainModelRegistry.all.map { it.experimentalConsent() }.toSet()
        )
        assertEquals(2, BrainModelRegistry.all.size)
        assertEquals(BrainModelRegistry.GEMMA_4_E2B, BrainModelRegistry.defaultProfile)
        BrainModelRegistry.all.forEach { assertEquals(it, BrainModelRegistry.resolveOrDefault(it.manifestId)) }
        assertEquals(2048, owl.maximumContextTokens)
        assertEquals(8192, owl.recommendedRamMb)
        assertTrue(GuiOwlArtifact.REQUIRED_AVAILABLE_BYTES > GuiOwlArtifact.DECODER_BYTES + GuiOwlArtifact.PROJECTOR_BYTES)
    }
}

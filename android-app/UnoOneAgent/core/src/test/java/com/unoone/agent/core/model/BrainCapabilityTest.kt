package com.unoone.agent.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins the capability contract that every gate reads instead of a model name. */
class BrainCapabilityTest {

    @Test
    fun textPlannerProfileDeclaresGenericLanesOnly() {
        val e2b = BrainModelRegistry.GEMMA_4_E2B
        assertTrue(e2b.supports(BrainCapability.CHAT))
        assertTrue(e2b.supports(BrainCapability.TOOL_PLANNING))
        assertTrue(e2b.supports(BrainCapability.DRAFTING))
        assertFalse(e2b.supports(BrainCapability.VISION))
        assertFalse(e2b.supports(BrainCapability.DEVICE_CONTROL))
    }

    @Test
    fun screenProfileDeclaresVisionAndDeviceControlOnly() {
        val owl = BrainModelRegistry.GUI_OWL_1_5_4B_INSTRUCT
        assertTrue(owl.supports(BrainCapability.VISION))
        assertTrue(owl.supports(BrainCapability.DEVICE_CONTROL))
        assertFalse(owl.supports(BrainCapability.CHAT))
        assertFalse(owl.supports(BrainCapability.TOOL_PLANNING))
        assertFalse(owl.supports(BrainCapability.DRAFTING))
    }

    @Test
    fun legacyPlanningFlagFollowsTheCapability() {
        BrainModelRegistry.all.forEach { spec ->
            assertEquals(spec.supports(BrainCapability.TOOL_PLANNING), spec.supportsToolPlanning)
        }
    }

    @Test
    fun everyProfileDeclaresCapabilitiesAndTheDefaultCanChat() {
        BrainModelRegistry.all.forEach { assertTrue(it.capabilities.isNotEmpty()) }
        assertTrue(BrainModelRegistry.defaultProfile.supports(BrainCapability.CHAT))
    }

    @Test
    fun catalogInvariantDeviceControlProfileIsAVisionLlamaProfile() {
        // Catalog invariant, not a gate: today the device-control protocol is served by the
        // llama.cpp image profile. A future profile may relax this only with its own adapter.
        BrainModelRegistry.all.filter { it.supports(BrainCapability.DEVICE_CONTROL) }.forEach { spec ->
            assertTrue(spec.supports(BrainCapability.VISION))
            assertEquals(BrainRuntime.LLAMA_CPP, spec.runtime)
        }
    }
}

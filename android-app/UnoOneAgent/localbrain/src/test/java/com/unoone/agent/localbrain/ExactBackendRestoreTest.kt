package com.unoone.agent.localbrain

import com.google.ai.edge.litertlm.Backend
import com.unoone.agent.core.model.BackendPreference
import com.unoone.agent.core.model.BackendQualificationChoice
import org.junit.Assert.*
import org.junit.Test

/** Backend selection only. No native load/inference or physical-device qualification. */
class ExactBackendRestoreTest {
    @Test fun previousActualBackendOverridesCurrentPreferenceWithoutFallback() {
        val planner = GemmaPlanner(BackendQualificationChoice.GPU)
        assertTrue(planner.backendsForLoad(BackendPreference.ANY, null).single() is Backend.GPU)
        assertTrue(planner.backendsForLoad(BackendPreference.ANY, "CPU").single() is Backend.CPU)
        // The narrow snapshot override did not mutate the current selection preference.
        assertTrue(planner.backendsForLoad(BackendPreference.ANY, null).single() is Backend.GPU)
        val cpu = GemmaPlanner(BackendQualificationChoice.CPU)
        assertTrue(cpu.backendsForLoad(BackendPreference.ANY, "GPU").single() is Backend.GPU)
        assertTrue(cpu.backendsForLoad(BackendPreference.ANY, null).single() is Backend.CPU)
    }
    @Test fun unknownSnapshotBackendIsNeverSilentlyMappedToCpu() {
        try {
            GemmaPlanner().backendsForLoad(BackendPreference.ANY, "unknown")
            fail("unknown previous backend must be refused")
        } catch (_: IllegalStateException) { }
    }
}

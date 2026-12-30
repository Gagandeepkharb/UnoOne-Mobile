package com.unoone.agent.core.modeladmission

import com.unoone.agent.core.modeladmission.ManualAdmission.Observation
import com.unoone.agent.core.modeladmission.ManualAdmission.Purpose
import com.unoone.agent.core.modeladmission.ManualAdmission.Profile
import com.unoone.agent.core.modeladmission.ManualAdmission.Probe
import com.unoone.agent.core.modeladmission.ManualAdmission.Provenance
import com.unoone.agent.core.modeladmission.ManualAdmission.RiskPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/** Pins the DOWNLOAD lane split: a memory-ESTIMATE miss annotates instead of denying a staging
 * transfer, while policy, runtime, probe, network and storage stay hard. LOAD (default) is unchanged. */
class ManualAdmissionDownloadPurposeTest {
    private fun <T> detected(v: T) = Observation.detected(v)
    private val p = Profile("a".repeat(64), "manual", 2048, 100, 100, 1000, 400, 10, setOf("lib.so"), availableReserve = 100, diskHeadroom = 100)
    private val probe = Probe(1000, detected(2000L), detected(1000L), detected(100L), detected(false),
        detected(500L), detected(10000L), detected(35), detected("arm64-v8a"), detected(setOf("asimd")), detected(setOf("lib.so")))
    private val policy = RiskPolicy(p.identity, 2048, 900, 100000, 100, 10000, false, true)
    private fun assess(pr: Probe = probe, po: RiskPolicy? = policy, purpose: Purpose = Purpose.LOAD,
        enabled: Boolean = true, connected: Boolean = true, metered: Boolean? = false,
        now: Long = 1000, loading: Boolean = false, storeBytes: Long = 0) =
        ManualAdmission.assess(p, pr, po, now, enabled, connected, metered, storeBytes, loading, purpose)

    @Test fun loadPurposeStillDeniesMemoryPressure() {
        val d = assess(pr = probe.copy(availableRam = detected(300)), purpose = Purpose.LOAD)
        assertFalse(d.allowed); assertEquals("MEMORY_PRESSURE", d.reason)
        assertEquals("PERMANENT_MEMORY_MISFIT", assess(pr = probe.copy(totalRam = detected(500), availableRam = detected(400)), purpose = Purpose.LOAD).reason)
        assertFalse(assess(pr = probe.copy(lowMemory = detected(true)), purpose = Purpose.LOAD).allowed)
    }

    @Test fun downloadPurposeAllowsMemoryPressureWithAnnotation() {
        val pressure = assess(pr = probe.copy(availableRam = detected(300)), purpose = Purpose.DOWNLOAD)
        assertTrue(pressure.allowed)
        assertTrue(pressure.reason.startsWith("MEMORY_PRESSURE (download may stage"))
        val misfit = assess(pr = probe.copy(totalRam = detected(500), availableRam = detected(400)), purpose = Purpose.DOWNLOAD)
        assertTrue(misfit.allowed)
        assertTrue(misfit.reason.startsWith("PERMANENT_MEMORY_MISFIT (download may stage"))
        val low = assess(pr = probe.copy(lowMemory = detected(true)), purpose = Purpose.DOWNLOAD)
        assertTrue(low.allowed); assertTrue(low.reason.startsWith("MEMORY_PRESSURE (download may stage"))
    }

    @Test fun downloadPurposeKeepsEveryOtherDenialHard() {
        assertFalse(assess(po = null, purpose = Purpose.DOWNLOAD).allowed)                        // no policy ack
        assertFalse(assess(enabled = false, purpose = Purpose.DOWNLOAD).allowed)
        assertFalse(assess(connected = false, purpose = Purpose.DOWNLOAD).allowed)
        assertFalse(assess(metered = true, purpose = Purpose.DOWNLOAD).allowed)                   // policy disallows metered
        assertFalse(assess(pr = probe.copy(storage = detected(50)), purpose = Purpose.DOWNLOAD).allowed) // INSUFFICIENT_STORAGE
        assertFalse(assess(pr = probe.copy(libraries = detected(emptySet())), purpose = Purpose.DOWNLOAD).allowed)
        assertEquals("STORAGE_POLICY_CAP", assess(po = policy.copy(maxDownloadBytes = 1), purpose = Purpose.DOWNLOAD).reason)
        assertEquals("MANUAL_UNQUALIFIED_RISK_ACCEPTED_NOT_RECOMMENDED", assess(purpose = Purpose.DOWNLOAD).reason)
    }

    @Test fun memoryAdvisoryCannotSkipDiskOrCaps() {
        val low = probe.copy(availableRam = detected(1L), heapAvailable = detected(1L), storage = detected(1L))
        assertEquals("INSUFFICIENT_STORAGE", assess(pr = low, purpose = Purpose.DOWNLOAD).reason)
        assertEquals("STORAGE_POLICY_CAP", assess(pr = low.copy(storage = detected(10000L)),
            po = policy.copy(maxStoreBytes = 1), purpose = Purpose.DOWNLOAD).reason)
    }
}

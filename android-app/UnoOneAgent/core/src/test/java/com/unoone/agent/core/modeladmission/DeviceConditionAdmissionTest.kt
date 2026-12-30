package com.unoone.agent.core.modeladmission

import com.unoone.agent.core.modeladmission.LoadAdmission.EvidenceState
import com.unoone.agent.core.modeladmission.LoadAdmission.Purpose
import com.unoone.agent.core.modeladmission.ManualAdmission.Observation
import org.junit.Assert.*
import org.junit.Test

/**
 * Resource-intelligence admission adapter: measured device conditions (thermal, battery-saver)
 * refuse loads the way measured low-memory does. Additive to the evidence rules — abstaining
 * readings refuse nothing, downloads are never conditioned, and charging lifts the battery refusal.
 */
class DeviceConditionAdmissionTest {
    private fun <T> d(v: T) = Observation.detected(v)
    private val gib = 1024L * 1024 * 1024
    private val modelBytes = 3_659_530_240L // synthetic fixture weights budget (numbers feed the budget math only)
    private val workingSet = AdmissionOverheads.workingSetEstimateBytes(modelBytes, 2048)
    private val identity = "c".repeat(64)
    private val profile = ManualAdmission.Profile(identity = identity, modelId = "gemma-4-e2b", contextTokens = 2048,
        downloadBytes = modelBytes, installedBytes = modelBytes,
        minimumTotalRam = 8192L * 1024 * 1024 - (1024L * 1024 * 1024 - 1),
        workingSetEstimate = workingSet, heapReserve = AdmissionOverheads.HEAP_BYTES,
        requiredLibraries = setOf("liblitertlm_jni.so"), availableReserve = AdmissionOverheads.AVAILABLE_RESERVE_BYTES,
        diskHeadroom = AdmissionOverheads.DISK_HEADROOM_BYTES, osReserve = AdmissionOverheads.OS_RESERVE_BYTES)
    private val eightGbTotal = 7_400L * 1024 * 1024
    private val now = 1_000_000L
    private fun probe() = ManualAdmission.Probe(now - 100, d(eightGbTotal), d(3 * gib), d(300L * 1024 * 1024),
        d(false), d(256L * 1024 * 1024), d(40 * gib), d(35), d("arm64-v8a"), d(setOf("asimd")),
        d(setOf("liblitertlm_jni.so")))
    private val policy = ManualAdmission.RiskPolicy(identity, 2048, now - 1000, now + 3_600_000, modelBytes, Long.MAX_VALUE, false, true)
    private fun decide(purpose: Purpose, condition: DeviceCondition?) =
        LoadAdmission.decide(profile, probe(), policy, LoadEvidence.NONE, purpose, now, true, true, false, 0, condition)

    // ---- blocker rules ------------------------------------------------------

    @Test fun severeThermalRefusesButModerateDoesNot() {
        assertEquals("THERMAL_SEVERE_THROTTLING",
            DeviceCondition(thermalStatus = DeviceCondition.THERMAL_SEVERE).admissionBlocker())
        assertEquals("THERMAL_SEVERE_THROTTLING",
            DeviceCondition(thermalStatus = DeviceCondition.THERMAL_CRITICAL).admissionBlocker())
        // MODERATE is throttling-adjacent, not a measured hard refusal: loads proceed, mirror reports it.
        assertNull(DeviceCondition(thermalStatus = DeviceCondition.THERMAL_MODERATE).admissionBlocker())
    }

    @Test fun lowBatteryOnlyBlocksInPowerSaveAndNotCharging() {
        assertEquals("LOW_BATTERY_POWER_SAVE",
            DeviceCondition(powerSaveMode = true, charging = false, batteryPercent = 10).admissionBlocker())
        // Full-saver boundary: 15% is still inside, 16% is not.
        assertEquals("LOW_BATTERY_POWER_SAVE",
            DeviceCondition(powerSaveMode = true, charging = false, batteryPercent = DeviceCondition.LOW_BATTERY_PCT).admissionBlocker())
        assertNull(DeviceCondition(powerSaveMode = true, charging = false, batteryPercent = 16).admissionBlocker())
        // Charging or battery-saver off lift the refusal.
        assertNull(DeviceCondition(powerSaveMode = true, charging = true, batteryPercent = 10).admissionBlocker())
        assertNull(DeviceCondition(powerSaveMode = false, charging = false, batteryPercent = 10).admissionBlocker())
    }

    @Test fun abstainingReadingsNeverFabricateAndThermalOverrides() {
        assertNull(DeviceCondition().admissionBlocker())
        // Unknown power-save/battery while thermal is fine refuses nothing.
        assertNull(DeviceCondition(powerSaveMode = true).admissionBlocker())
        assertNull(DeviceCondition(powerSaveMode = true, charging = null, batteryPercent = 10).admissionBlocker())
        // Either refusal is reported when present.
        assertEquals("THERMAL_SEVERE_THROTTLING",
            DeviceCondition(thermalStatus = 3, powerSaveMode = true, charging = false, batteryPercent = 10).admissionBlocker())
    }

    @Test fun mirroredThermalVocabularyMatchesTheContract() {
        assertEquals("NOMINAL", DeviceCondition(thermalStatus = 0).mirroredThermal())
        assertEquals("WARM", DeviceCondition(thermalStatus = 1).mirroredThermal())
        assertEquals("THROTTLED", DeviceCondition(thermalStatus = 2).mirroredThermal())
        assertEquals("CRITICAL", DeviceCondition(thermalStatus = 3).mirroredThermal())
        assertEquals("CRITICAL", DeviceCondition(thermalStatus = 6).mirroredThermal())
        assertNull(DeviceCondition(thermalStatus = null).mirroredThermal())
    }

    // ---- integration with the single decision function ----------------------

    @Test fun measuredConditionRefusesOrdinaryLoadsAndOverridesEvidence() {
        val severe = DeviceCondition(thermalStatus = DeviceCondition.THERMAL_SEVERE)
        for (purpose in listOf(Purpose.EXPLICIT_LOAD, Purpose.BOOT_LOAD)) {
            val decision = decide(purpose, severe)
            assertFalse(purpose.name, decision.allowed)
            assertEquals("condition refusals are measured facts, never overridable by evidence",
                "THERMAL_SEVERE_THROTTLING", decision.reason)
        }
        val activation = decide(Purpose.ACTIVATION, severe)
        assertFalse(activation.allowed)
        assertEquals("THERMAL_SEVERE_THROTTLING", activation.reason)
    }

    @Test fun abstinentConditionLeavesEveryExistingDecisionUntouched() {
        // null condition = the pre-adapter behaviour, byte-identical
        for (purpose in listOf(Purpose.EXPLICIT_LOAD, Purpose.BOOT_LOAD)) {
            assertEquals(
                decide(purpose, null).reason,
                decide(purpose, DeviceCondition()).reason,
            )
        }
        // A nominal reading with a full battery refuses nothing.
        assertTrue(decide(Purpose.BOOT_LOAD, DeviceCondition(thermalStatus = 0, powerSaveMode = false, batteryPercent = 90, charging = true)).allowed
            == decide(Purpose.BOOT_LOAD, null).allowed)
    }

    @Test fun downloadsAreNeverConditioned() {
        // Even a severe-thermal reading does not touch the DOWNLOAD lane.
        val download = decide(Purpose.DOWNLOAD, DeviceCondition(thermalStatus = 3, powerSaveMode = true, charging = false, batteryPercent = 5))
        assertEquals(decide(Purpose.DOWNLOAD, null).allowed, download.allowed)
        assertEquals(decide(Purpose.DOWNLOAD, null).reason, download.reason)
        assertEquals(EvidenceState.UNKNOWN, download.evidence)
    }

    @Test fun lowBatteryPowerSaveRefusesBeforeEvidenceOverride() {
        val worksHere = LoadEvidence(
            latestReceipt = NativeLoadReceipt(modelId = "gemma-4-e2b", identity = identity, deviceFingerprint = "d".repeat(64),
                outcome = NativeLoadReceipt.Outcome.PASSED, reason = "", backend = "CPU", recordedAtMs = 500, lane = "EXPLICIT_LOAD"),
            everPassedHere = true,
        )
        // The "Works here" receipt normally overrides the borderline estimate; a measured
        // battery/thermal condition is a measured fact and still refuses the load.
        val decision = LoadAdmission.decide(profile, probe(), policy, worksHere, Purpose.EXPLICIT_LOAD, now,
            true, true, false, 0, DeviceCondition(powerSaveMode = true, charging = false, batteryPercent = 8))
        assertFalse(decision.allowed)
        assertEquals("LOW_BATTERY_POWER_SAVE", decision.reason)
    }
}
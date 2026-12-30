package com.unoone.agent.core.modeladmission

import com.unoone.agent.core.modeladmission.LoadAdmission.Purpose
import com.unoone.agent.core.modeladmission.ManualAdmission.Observation
import org.junit.Assert.*
import org.junit.Test

/** Activation can measure an estimate miss only with current explicit consent.
 * OS low-memory and compatibility failures remain hard, regardless of smoke/evidence.
 */
class ActivationLaneTest {
    private fun <T> d(v: T) = Observation.detected(v)
    private val gib = 1024L * 1024 * 1024
    private val e2bBytes = 2_588_147_712L
    private val workingSet = AdmissionOverheads.workingSetEstimateBytes(e2bBytes, 8192)
    private val identity = "a".repeat(64)
    private val profile = ManualAdmission.Profile(identity = identity, modelId = "gemma-4-e2b", contextTokens = 8192,
        downloadBytes = e2bBytes, installedBytes = e2bBytes,
        minimumTotalRam = 8192L * 1024 * 1024 - (1024L * 1024 * 1024 - 1),
        workingSetEstimate = workingSet, heapReserve = AdmissionOverheads.HEAP_BYTES,
        requiredLibraries = setOf("liblitertlm_jni.so"), availableReserve = AdmissionOverheads.AVAILABLE_RESERVE_BYTES,
        diskHeadroom = AdmissionOverheads.DISK_HEADROOM_BYTES, osReserve = AdmissionOverheads.OS_RESERVE_BYTES)
    private val now = 1_000_000L
    private fun probe(available: Long = 3 * gib, total: Long = 12 * gib, low: Boolean = false,
        heap: Long = 512L * 1024 * 1024, libs: Set<String> = setOf("liblitertlm_jni.so")) =
        ManualAdmission.Probe(now - 100, d(total), d(available), d(300L * 1024 * 1024), d(low),
            d(heap), d(60 * gib), d(57), d("arm64-v8a"), d(setOf("asimd")), d(libs))
    private val policy = ManualAdmission.RiskPolicy(identity = identity, contextTokens = 8192,
        approvedAtMs = now - 1000, expiresAtMs = now + 3_600_000,
        maxDownloadBytes = e2bBytes, maxStoreBytes = Long.MAX_VALUE,
        allowMetered = false, acknowledgeUnqualified = true)
    private fun decide(purpose: Purpose, p: ManualAdmission.Probe = probe(),
        po: ManualAdmission.RiskPolicy? = policy, measured: Boolean = false,
        profileOverride: ManualAdmission.Profile = profile) =
        LoadAdmission.decide(profileOverride, p, po, LoadEvidence.NONE, purpose, now, true, true, false, 0,
            DeviceCondition(), measured)

    private fun transactional(decision: LoadAdmission.Decision): Boolean =
        decision.allowed && decision.reason.startsWith(LoadAdmission.MANUAL_RISK_TRANSACTIONAL_SMOKE)

    @Test fun heapMisfitEstimateIsAdvisoryOnActivationOnly() {
        val tight = probe(heap = 100L * 1024 * 1024)
        val activation = decide(Purpose.ACTIVATION, tight)
        assertTrue(transactional(activation))
        assertTrue(activation.reason.contains("PERMANENT_MEMORY_MISFIT"))
        val explicit = decide(Purpose.EXPLICIT_LOAD, tight)
        assertFalse(explicit.allowed)
        assertEquals("PERMANENT_MEMORY_MISFIT", explicit.reason)
    }

    @Test fun missingStaleOrMismatchedConsentRefusesActivation() {
        val cases = listOf(
            null to "LOCAL_RISK_POLICY_REQUIRED",
            policy.copy(acknowledgeUnqualified = false) to "LOCAL_RISK_POLICY_REQUIRED",
            policy.copy(expiresAtMs = now) to "POLICY_EXPIRED",
            policy.copy(approvedAtMs = now + 1) to "POLICY_EXPIRED",
            policy.copy(identity = "b".repeat(64)) to "POLICY_PROFILE_CHANGED",
            policy.copy(contextTokens = 4096) to "POLICY_PROFILE_CHANGED"
        )
        for ((consent, reason) in cases) for (measured in listOf(false, true)) {
            val decision = decide(Purpose.ACTIVATION, po = consent, measured = measured)
            assertFalse("$reason measured=$measured: $decision", decision.allowed)
            assertEquals(reason, decision.reason)
        }
    }

    @Test fun measuredLowMemoryIsHardRefusalEvenAfterSmokeOrWithoutPolicy() {
        for (purpose in listOf(Purpose.ACTIVATION, Purpose.EXPLICIT_LOAD))
            for (measured in listOf(false, true)) for (consent in listOf(policy, null)) {
                val decision = decide(purpose, p = probe(low = true), po = consent, measured = measured)
                assertFalse(decision.allowed)
                assertEquals(LoadAdmission.MEMORY_PRESSURE_NOW, decision.reason)
            }
    }

    @Test fun physicallyImpossibleAndRuntimeMismatchStillRefuseActivation() {
        val tooBig = decide(Purpose.ACTIVATION, p = probe(total = e2bBytes - 1, available = 1))
        assertFalse(tooBig.allowed)
        assertEquals(LoadAdmission.PHYSICALLY_IMPOSSIBLE, tooBig.reason)
        val wrongRuntime = decide(Purpose.ACTIVATION, p = probe(libs = emptySet()))
        assertFalse(wrongRuntime.allowed)
        assertEquals("RUNTIME_MISMATCH", wrongRuntime.reason)
    }

    @Test fun smokeFlagDoesNotMintEvidenceOrWaiveCurrentConsent() {
        for (measured in listOf(false, true)) {
            val decision = decide(Purpose.ACTIVATION, p = probe(), measured = measured)
            assertTrue(transactional(decision))
            assertEquals(LoadAdmission.EvidenceState.UNKNOWN, decision.evidence)
            assertFalse(decision.note.contains("PASSED"))
        }
    }

    @Test fun actualReceiptNamesEvidenceOnlyWithHealthyConditionsAndConsent() {
        val receipt = NativeLoadReceipt(modelId = profile.modelId, identity = identity,
            deviceFingerprint = "this-device", outcome = NativeLoadReceipt.Outcome.PASSED,
            recordedAtMs = now - 500, lane = "ACTIVATION")
        val evidence = LoadEvidence(latestReceipt = receipt, everPassedHere = true)
        fun admission(p: ManualAdmission.Probe, consent: ManualAdmission.RiskPolicy?) =
            LoadAdmission.decide(profile, p, consent, evidence, Purpose.ACTIVATION, now,
                true, true, false, 0, DeviceCondition(), true)
        val healthy = admission(probe(), policy)
        assertTrue(healthy.allowed)
        assertEquals(LoadAdmission.EvidenceState.WORKS_HERE, healthy.evidence)
        assertTrue(healthy.reason.startsWith(LoadAdmission.EVIDENCE_BEATS_ESTIMATE))
        val low = admission(probe(low = true), policy)
        assertFalse(low.allowed)
        assertEquals(LoadAdmission.MEMORY_PRESSURE_NOW, low.reason)
        val noConsent = admission(probe(), null)
        assertFalse(noConsent.allowed)
        assertEquals("LOCAL_RISK_POLICY_REQUIRED", noConsent.reason)
    }

    @Test fun disabledGateRefusesActivationToo() {
        assertFalse(LoadAdmission.decide(profile, probe(), policy, LoadEvidence.NONE, Purpose.ACTIVATION, now,
            false, true, false, 0, DeviceCondition(), false).allowed)
    }
}

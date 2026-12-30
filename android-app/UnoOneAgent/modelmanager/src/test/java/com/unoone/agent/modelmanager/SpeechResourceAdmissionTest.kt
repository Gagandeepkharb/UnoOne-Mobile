package com.unoone.agent.modelmanager
import com.unoone.agent.core.modeladmission.ManualAdmission
import com.unoone.agent.core.modeladmission.ManualAdmission.Observation
import org.junit.Assert.*
import org.junit.Test
class SpeechResourceAdmissionTest {
    private fun <T> d(v:T) = Observation.detected(v)
    private val p = ManualAdmission.Profile("reviewed", "speech", 0, 100, 300, 100, 500, 10, setOf("sherpa"), availableReserve=100, diskHeadroom=100, osReserve=200)
    private val probe = ManualAdmission.Probe(1000, d(4000L), d(2500L), d(100L), d(false), d(100L), d(9000L), d(35), d("arm64-v8a"), d(setOf("asimd")), d(setOf("sherpa")))
    @Test fun disabledAlreadyStagedIsDeniedBeforeAllocation() { assertEquals("DISABLED", SpeechResourceAdmission.check(p,probe,0,500,500,false)) }
    @Test fun currentLowMemoryAndUnknownPressureAreNeverOverridden() {
        assertEquals("MEMORY_PRESSURE_NOW", SpeechResourceAdmission.check(p,probe.copy(lowMemory=d(true)),0,500,500,true))
        assertEquals("UNKNOWN_MEMORY_PRESSURE", SpeechResourceAdmission.check(p,probe.copy(lowMemory=Observation.unknown()),0,500,500,true))
    }
    @Test fun oldPlusCandidateCannotOvercommitEvenWhenEachFits() {
        assertNull(SpeechResourceAdmission.check(p,probe,1000,1500,1500,true))
        assertEquals("SPEECH_AGGREGATE_ESTIMATE_MISFIT", SpeechResourceAdmission.check(p,probe,2500,1500,1500,true))
        assertEquals("SPEECH_AVAILABLE_ESTIMATE_MISFIT", SpeechResourceAdmission.check(p,probe.copy(availableRam=d(1000L)),1000,1500,1500,true))
    }
    @Test fun postAllocationStillChecksDistressButDoesNotDoubleChargeAvailableRam() {
        assertNull(SpeechResourceAdmission.check(p,probe.copy(availableRam=d(200L)),1000,1500,0,true))
        assertEquals("MEMORY_PRESSURE_NOW", SpeechResourceAdmission.check(p,probe.copy(availableRam=d(100L)),1000,1500,0,true))
    }
    @Test fun stageRequiresCurrentIdentityBoundConsentNoSmokeBypass() {
        val policy=ManualAdmission.RiskPolicy("reviewed",0,900,1100,100,1000,false,true)
        assertNull(SpeechResourceAdmission.consent(p,policy,1000))
        assertEquals("LOCAL_RISK_POLICY_REQUIRED",SpeechResourceAdmission.consent(p,null,1000))
        assertEquals("POLICY_EXPIRED",SpeechResourceAdmission.consent(p,policy,1100))
        assertEquals("POLICY_PROFILE_CHANGED",SpeechResourceAdmission.consent(p.copy(identity="changed"),policy,1000))
    }
    @Test fun unknownCompatibilityAndThermalFailClosed() {
        assertEquals("UNKNOWN_RUNTIME_COMPATIBILITY",SpeechResourceAdmission.check(p,probe.copy(libraries=Observation.unknown()),0,500,500,true))
        assertEquals("THERMAL",SpeechResourceAdmission.check(p,probe,0,500,500,true,"THERMAL"))
    }
}

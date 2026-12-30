package com.unoone.agent.smartdeploy

import com.unoone.agent.languagepacks.LanguagePackOperationResult
import com.unoone.agent.smartdeploy.SmartDeployMobile.Phase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SmartDeployStateTest {
    @Test fun aMeteredWifiOrOfflinePhoneNeverStartsAnAutomaticTransfer() {
        for (enabled in listOf(false, true)) for (offline in listOf(false, true))
            for (metered in listOf(false, true)) for (validated in listOf(false, true)) {
                assertEquals(enabled && !offline && !metered && validated,
                    PackSetupPolicy.canStart(enabled, offline, metered, validated))
            }
    }

    @Test fun installerFailureOrStagingCannotAdvertiseReady() {
        assertEquals(Phase.FAILED, PackSetupPolicy.outcome(LanguagePackOperationResult.Failure("test"), false))
        assertEquals(Phase.REVIEW, PackSetupPolicy.outcome(LanguagePackOperationResult.Staged("test"), false))
        assertEquals(Phase.REVIEW, PackSetupPolicy.outcome(LanguagePackOperationResult.Success("test"), false))
        assertEquals(Phase.DONE, PackSetupPolicy.outcome(LanguagePackOperationResult.Success("test"), true))
    }

    @Test fun theNextOpenCanRetryWithoutStartingTwoInstallers() {
        val gate = PackSetupGate()
        assertTrue(gate.begin())
        assertFalse(gate.begin())
        gate.finish()
        assertTrue(gate.begin())
    }

    @Test fun aReadyDownloadStopsPollingImmediately() = runBlocking {
        var probes = 0
        assertTrue(awaitVerifiedStage(wait = { fail("Unnecessary wait") }) { ++probes == 1 })
        assertEquals(1, probes)
    }

    @Test fun anUnfinishedStageHasABoundedWait() = runBlocking {
        var waits = 0
        assertFalse(awaitVerifiedStage(wait = { waits++ }) { false })
        assertEquals(15, waits)
    }

    @Test fun instructionsLeadToReviewWithoutClaimingActivation() {
        assertTrue(PackSetupPolicy.REVIEW.contains("Offline Languages"))
        assertTrue(PackSetupPolicy.WAIT.contains("unmetered"))
        assertTrue(PackSetupPolicy.FAILED.contains("retry"))
    }
}

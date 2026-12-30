package com.unoone.agent.smartdeploy

import com.unoone.agent.languagepacks.LanguagePackOperationResult
import com.unoone.agent.smartdeploy.SmartDeployMobile.Phase
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

internal class PackSetupGate {
    private val busy = AtomicBoolean(false)
    fun begin() = busy.compareAndSet(false, true)
    fun finish() { busy.set(false) }
}

internal object PackSetupPolicy {
    const val WAIT = "Voice setup paused. Reopen UnoOne on an unmetered connection or review Offline Languages."
    const val REVIEW = "Open Offline Languages to review or activate the voice pack."
    const val FAILED = "Voice setup paused. Open Offline Languages to check storage and retry."

    fun canStart(enabled: Boolean, offlineOnly: Boolean, metered: Boolean, validated: Boolean) =
        enabled && !offlineOnly && !metered && validated

    fun outcome(result: LanguagePackOperationResult, verified: Boolean) = when (result) {
        is LanguagePackOperationResult.Failure -> Phase.FAILED
        is LanguagePackOperationResult.Staged -> Phase.REVIEW
        is LanguagePackOperationResult.Success -> if (verified) Phase.DONE else Phase.REVIEW
    }
}

internal suspend fun awaitVerifiedStage(
    wait: suspend () -> Unit = { delay(2_000) },
    ready: suspend () -> Boolean
): Boolean {
    repeat(15) {
        if (ready()) return true
        wait()
    }
    return ready()
}

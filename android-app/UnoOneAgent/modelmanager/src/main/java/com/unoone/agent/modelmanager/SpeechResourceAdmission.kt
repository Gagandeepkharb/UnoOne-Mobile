package com.unoone.agent.modelmanager

import com.unoone.agent.core.modeladmission.ManualAdmission

/** Speech has simultaneous old + candidate engines, unlike single-resident brain activation.
 * Estimates are conservative policy budgets, not measured memory and never receipt-overridden. */
object SpeechResourceAdmission {
    fun consent(profile: ManualAdmission.Profile, policy: ManualAdmission.RiskPolicy?, now: Long): String? {
        val grant = policy ?: return "LOCAL_RISK_POLICY_REQUIRED"
        if (!grant.acknowledgeUnqualified || grant.identity != profile.identity || grant.contextTokens != profile.contextTokens) return "POLICY_PROFILE_CHANGED"
        if (grant.approvedAtMs > now || now >= grant.expiresAtMs) return "POLICY_EXPIRED"
        return null
    }
    fun check(profile: ManualAdmission.Profile, probe: ManualAdmission.Probe,
        residentEstimate: Long, candidateEstimate: Long, remainingEstimate: Long,
        enabled: Boolean, conditionBlocker: String? = null): String? {
        if (!enabled) return "DISABLED"
        ManualAdmission.hardFailure(profile, probe, 0)?.let { return it }
        conditionBlocker?.let { return it }
        val total = probe.totalRam.measured() ?: return "UNKNOWN_TOTAL_RAM"
        val available = probe.availableRam.measured() ?: return "UNKNOWN_AVAILABLE_RAM"
        val threshold = probe.lowMemoryThreshold.measured() ?: return "UNKNOWN_LOW_MEMORY_THRESHOLD"
        val low = probe.lowMemory.measured() ?: return "UNKNOWN_MEMORY_PRESSURE"
        if (low || available <= threshold) return "MEMORY_PRESSURE_NOW"
        if (probe.api.measured() == null || probe.abi.measured() == null ||
            probe.cpuFeatures.measured() == null || probe.libraries.measured() == null) return "UNKNOWN_RUNTIME_COMPATIBILITY"
        val heap = probe.heapAvailable.measured() ?: return "UNKNOWN_HEAP"
        return try {
            require(residentEstimate >= 0 && candidateEstimate > 0 && remainingEstimate in 0..candidateEstimate)
            val aggregate = Math.addExact(residentEstimate, candidateEstimate)
            val totalRequired = Math.addExact(aggregate, profile.osReserve ?: profile.availableReserve)
            val freeRequired = Math.addExact(remainingEstimate, maxOf(threshold, profile.availableReserve))
            when {
                total < profile.minimumTotalRam || total < totalRequired || heap < profile.heapReserve ||
                    probe.nativeProcessLimit.measured()?.let { aggregate > it } == true -> "SPEECH_AGGREGATE_ESTIMATE_MISFIT"
                available < freeRequired -> "SPEECH_AVAILABLE_ESTIMATE_MISFIT"
                else -> null
            }
        } catch (_: Exception) { "INVALID_SPEECH_BUDGET" }
    }
}

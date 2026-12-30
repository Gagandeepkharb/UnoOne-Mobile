package com.unoone.agent.core.modeladmission

/** Owner-language for model admission failures. Raw reason codes never reach the UI. */
object LoadReason {
    const val CONSENT_EXPIRED = "Your saved approval to load the on-device model has expired. " +
        "Approve again to load it — the model files are still on this phone."
    const val CONSENT_MISSING = "This phone has no saved approval to load the model yet. Approve once to load it."
    const val PROFILE_CHANGED = "The model profile changed since you approved it. Review it and approve again."

    fun human(reason: String?): String = when {
        reason.isNullOrBlank() -> ""
        reason.contains("POLICY_EXPIRED") -> CONSENT_EXPIRED
        reason.contains("LOCAL_RISK_POLICY_REQUIRED") -> CONSENT_MISSING
        reason.contains("POLICY_PROFILE_CHANGED") -> PROFILE_CHANGED
        else -> reason
    }

    /** Activation details arrive as "…; NOT_NEEDED; Fresh native admission denied — POLICY_EXPIRED". */
    fun humanDetail(detail: String): String = when {
        detail.contains("POLICY_EXPIRED") -> CONSENT_EXPIRED
        detail.contains("LOCAL_RISK_POLICY_REQUIRED") -> CONSENT_MISSING
        detail.contains("POLICY_PROFILE_CHANGED") -> PROFILE_CHANGED
        else -> detail
    }
}

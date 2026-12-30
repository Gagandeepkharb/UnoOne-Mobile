package com.unoone.agent.safety

import android.content.Context
import androidx.core.content.edit
import com.unoone.agent.core.model.RiskLevel

/** User-selected optional-judge posture. STANDARD runs the on-device judge; RELAXED and
 * OFF skip that extra pass. Every posture enforces deterministic BLOCK, exact scope and
 * explicit sensitive-action confirmation. Background work cannot authorize sensitive actions.
 * Legacy persisted enum values remain compatible; OFF is not an authority bypass.
 */
enum class SecurityLevel {
    STANDARD,
    RELAXED,
    OFF;

    /** Every posture has the same deterministic authority floor. Only the optional judge differs. */
    fun decision(risk: RiskLevel, background: Boolean): SecurityDecision = when (risk) {
        RiskLevel.BLOCK -> SecurityDecision.BLOCK
        RiskLevel.CONFIRM, RiskLevel.STRONG_CONFIRM -> if (background) SecurityDecision.FOREGROUND_REVIEW else SecurityDecision.CONFIRM
        RiskLevel.DIRECT -> SecurityDecision.ALLOW
    }

    companion object {
        const val PREF_NAME = "unoone_settings"
        const val PREF_KEY = "security_level"

        /** Current level from prefs, defaulting to [STANDARD] (never silently weaken safety). */
        fun current(context: Context): SecurityLevel {
            val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(PREF_KEY, STANDARD.name)
            return entries.firstOrNull { it.name == raw } ?: STANDARD
        }

        /** Persist [level]. Called by [com.unoone.agent.ui.viewmodel.SettingsViewModel]. */
        fun set(context: Context, level: SecurityLevel) {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit { putString(PREF_KEY, level.name) }
        }
    }
}

enum class SecurityDecision { ALLOW, CONFIRM, BLOCK, FOREGROUND_REVIEW }

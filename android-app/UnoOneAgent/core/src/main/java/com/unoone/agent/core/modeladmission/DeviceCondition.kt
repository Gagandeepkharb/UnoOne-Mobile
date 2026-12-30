package com.unoone.agent.core.modeladmission

/**
 * Resource-intelligence admission adapter — live device condition (thermal, battery, power-save):
 * readings the Android host now measures before a brain load, closing the mobile-side gap in the
 * admission pipeline. The admission contract already carries a thermal vocabulary end to end
 * ([AdmissionMirror]); this maps Android's [android.os.PowerManager] readings into it.
 *
 * HARD RULES of this adapter, additive to the existing evidence-beats-estimate rules:
 * - A measured SEVERE-or-worse thermal status refuses any load (the model would throttle to
 *   unusable latency and burn the battery), exactly like a measured `MEMORY_PRESSURE_NOW`.
 * - Battery-saver with a ≤15% battery does NOT load (a model load on a nearly-empty un-plugged
 *   phone in battery-saver is the exact case the battery-management lane exists for).
 * - Charging lifts the battery refusal; thermal has no override (measured fact).
 * - Every unavailable sensor abstains ([null]); this adapter NEVER fabricates a reading, and an
 *   all-unknown condition refuses nothing. Downloads are never conditioned, only loads.
 */
data class DeviceCondition(
    /** Current thermal status in [android.os.PowerManager] semantics (API 29+), or null. */
    val thermalStatus: Int? = null,
    /** Battery-saver mode, or null when unknown. */
    val powerSaveMode: Boolean? = null,
    /** Battery capacity 0..100, or null when unknown. */
    val batteryPercent: Int? = null,
    /** Charging state, or null when unknown. */
    val charging: Boolean? = null,
) {
    /**
     * A load-blocking measured condition, as the admission reason used for the refusal, or null
     * when nothing measured blocks a load.
     */
    fun admissionBlocker(): String? = when {
        thermalStatus != null && thermalStatus >= THERMAL_SEVERE -> "THERMAL_SEVERE_THROTTLING"
        powerSaveMode == true && charging == false &&
            batteryPercent != null && batteryPercent in 0..LOW_BATTERY_PCT -> "LOW_BATTERY_POWER_SAVE"
        else -> null
    }

    /**
     * The contract's thermal vocabulary for mirrors and UI ([AdmissionMirror]): NOMINAL,
     * WARM (limited headroom), THROTTLED, CRITICAL. Unknown abstains — never defaults to NOMINAL.
     */
    fun mirroredThermal(): String? = when (thermalStatus) {
        null -> null
        THERMAL_NONE -> "NOMINAL"
        THERMAL_LIGHT -> "WARM"
        THERMAL_MODERATE -> "THROTTLED"
        else -> "CRITICAL"
    }

    companion object {
        /** Mirror of android.os.PowerManager.THERMAL_STATUS_NONE .. CRITICAL (kept contract-side
         * so the admission pipeline stays free of android.os and testable JVM-pure). */
        const val THERMAL_NONE = 0
        const val THERMAL_LIGHT = 1
        const val THERMAL_MODERATE = 2
        const val THERMAL_SEVERE = 3
        const val THERMAL_CRITICAL = 4

        /** Below this battery (and in battery-saver, and not charging) a load is refused. */
        const val LOW_BATTERY_PCT = 15
    }
}
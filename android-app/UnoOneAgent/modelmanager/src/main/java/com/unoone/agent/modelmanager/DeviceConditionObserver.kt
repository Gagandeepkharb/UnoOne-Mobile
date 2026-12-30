package com.unoone.agent.modelmanager

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.unoone.agent.core.modeladmission.DeviceCondition

/**
 * Reads the live device condition (resource-intelligence admission adapter) from Android.
 * Every sensor that is unavailable, fails, or lands outside its documented range ABSTAINS —
 * the observer nulls it instead of approximating, so admission never acts on a reading this
 * host did not actually make.
 */
class DeviceConditionObserver(private val context: Context) {

    private val powerManager: PowerManager? =
        runCatching { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()

    fun observe(): DeviceCondition = DeviceCondition(
        thermalStatus = runCatching { currentThermalStatus() }.getOrNull(),
        powerSaveMode = runCatching { powerManager?.isPowerSaveMode }.getOrNull(),
        batteryPercent = runCatching { batteryState().percent }.getOrNull(),
        charging = runCatching { batteryState().charging }.getOrNull(),
    )

    private fun currentThermalStatus(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null // API before 29 cannot measure
        return powerManager?.currentThermalStatus
    }

    private data class BatteryReading(val percent: Int?, val charging: Boolean?)

    private fun batteryState(): BatteryReading {
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val percent = battery
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            // getIntProperty yields 0 when the property is not present — that is absence, not 0%.
            ?.takeIf { it in 1..100 }
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = if (status in BATTERY_KNOWN_STATUS_RANGE) status ==
            BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL else null
        return BatteryReading(percent, charging)
    }

    private companion object {
        /** BATTERY_STATUS_* range (UNKNOWN=-1..FULL=5): outside it the reading is absent. */
        val BATTERY_KNOWN_STATUS_RANGE = 0..5
    }
}
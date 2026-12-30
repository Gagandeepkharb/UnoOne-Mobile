package com.unoone.agent.awareness

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * 2026-11-14 p28 awareness leg (owner: chat should know where I am, like UnoOne Power).
 * Uses ONLY last-known coarse fixes from passive/network providers that the system already
 * maintains - it never triggers a GPS acquisition, never records or stores a location, and
 * returns null (honest absence) when permission is not granted or a fix cannot be resolved.
 * The line carries the "approximate" qualifier so the planner never presents a precise address.
 */
object LocationAwareness {
    private const val TAG = "UnoOneLoc"

    fun descriptiveLocation(context: Context): String? {
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (lm == null) { android.util.Log.d(TAG, "no LocationManager service"); return null }
            if (ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_COARSE_LOCATION
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                android.util.Log.d(TAG, "coarse permission NOT granted at query time")
                return null // owner has not granted location - honestly omit, never guess
            }
            val providers = listOf(LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER)
            for (provider in providers) {
                val loc = try { lm.getLastKnownLocation(provider) } catch (_: SecurityException) { null }
                android.util.Log.d(TAG, "provider=$provider fix=${loc?.latitude?.toString()?.take(8) ?: "null"},${loc?.longitude?.toString()?.take(8) ?: "null"}")
                if (loc == null) continue
                val addresses = try {
                    Geocoder(context, Locale.getDefault()).getFromLocation(loc.latitude, loc.longitude, 1)
                } catch (e: Exception) { android.util.Log.d(TAG, "geocoder threw: ${e.javaClass.simpleName}: ${e.message}"); null }
                val first = addresses?.firstOrNull() ?: continue
                val parts = listOfNotNull(first.locality ?: first.subAdminArea, first.adminArea).take(2)
                if (parts.size >= 1 && parts.all { it.isNotBlank() }) {
                    val line = "near " + parts.joinToString(", ") + " (approximate)"
                    android.util.Log.d(TAG, "geocoder line: $line")
                    return line
                }
            }
            // Geocoder backend unavailable (some MIUI builds have no resolved address service):
            // degrade HONESTLY to coarse coordinates from the freshest of the two providers.
            var best: android.location.Location? = null
            for (provider in providers) {
                val loc = try { lm.getLastKnownLocation(provider) ?: continue } catch (_: SecurityException) { continue }
                if (best == null || loc.time > best!!.time) best = loc
            }
            best?.let { loc ->
                val line = String.format(
                    java.util.Locale.US,
                    "near %.2f, %.2f (approximate coordinates; locality unavailable)", loc.latitude, loc.longitude
                )
                android.util.Log.d(TAG, "fallback line: $line")
                return line
            }
            android.util.Log.d(TAG, "no fix from any provider - returning null")
            null
        } catch (_: Exception) { null }
    }
}

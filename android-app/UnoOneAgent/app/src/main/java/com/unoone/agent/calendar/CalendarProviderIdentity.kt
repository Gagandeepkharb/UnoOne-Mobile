package com.unoone.agent.calendar

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CalendarContract
import java.security.MessageDigest

/** Exact resolver identity, not a package-name allowlist. A replacement/OS/app build invalidates
 * the receipt. Identity is sampled at preparation and every dispatch/readback boundary. */
internal object CalendarProviderIdentity {
    @Suppress("DEPRECATION")
    fun resolve(context: Context): String {
        val pm=context.packageManager
        val provider=checkNotNull(pm.resolveContentProvider(CalendarContract.AUTHORITY,0))
        check(provider.enabled && provider.applicationInfo.enabled)
        val info=pm.getPackageInfo(provider.packageName,PackageManager.GET_SIGNING_CERTIFICATES)
        val signatures=checkNotNull(info.signingInfo).apkContentsSigners
        check(signatures.isNotEmpty())
        val signers=signatures.map { signature -> MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) } }.sorted()
        val own=pm.getPackageInfo(context.packageName,0)
        return listOf("calendar-provider-identity-v1",CalendarContract.AUTHORITY,
            provider.packageName,provider.name,provider.authority,provider.applicationInfo.uid.toString(),
            info.longVersionCode.toString(),info.lastUpdateTime.toString(),signers.joinToString(","),
            Build.FINGERPRINT,Build.VERSION.INCREMENTAL,Build.VERSION.SECURITY_PATCH,
            context.packageName,own.longVersionCode.toString(),own.lastUpdateTime.toString()).joinToString("\n")
    }
}

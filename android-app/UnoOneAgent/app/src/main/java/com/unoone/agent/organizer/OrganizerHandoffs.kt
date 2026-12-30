package com.unoone.agent.organizer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.unoone.agent.core.runtime.AgentRuntimeGate

/** Source-derived choices only. Explicit foreground review precedes every dialer handoff. */
data class OrganizerContact(val name: String, val number: String)
data class OrganizerContacts(val availability: String, val choices: List<OrganizerContact>)
data class OrganizerMailApp(val label: String, val packageName: String)

object OrganizerHandoffs {
    /** No USSD, pauses, extensions or service codes. Contact text cannot become an intent scheme. */
    fun dialNumber(raw: String): String {
        require(raw.length in 1..40 && raw.all { it.isDigit() && it in '0'..'9' || it in "+() .-" }) { "Unsupported number; open Contacts manually" }
        val value = raw.filter { it in '0'..'9' || it == '+' }
        require(Regex("\\+?[0-9]{3,20}").matches(value)) { "Number cannot be safely handed to the dialer" }
        return value
    }

    fun lookup(context: Context, name: String): OrganizerContacts {
        check(AgentRuntimeGate.isEnabled()) { "UnoOne is disabled" }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            return OrganizerContacts("Contacts permission not granted; no contacts read", emptyList())
        require(name.trim().length in 2..80) { "Enter 2–80 characters of the contact name" }
        return try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI.buildUpon().appendPath(name.trim()).build()
            val cursor = context.contentResolver.query(uri,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")
                ?: return OrganizerContacts("Contacts provider unavailable", emptyList())
            val rows = mutableListOf<OrganizerContact>()
            var truncated = false
            var examined = 0
            cursor.use {
                while (it.moveToNext()) {
                    if (++examined > 20) { truncated = true; break }
                    val number = runCatching { dialNumber(it.getString(1).orEmpty()) }.getOrNull() ?: continue
                    rows += OrganizerContact(it.getString(0).orEmpty().take(160), number)
                }
            }
            OrganizerContacts("Device contacts · ${if (truncated) "partial, first 20 rows" else "bounded results"}; select and review a number. Unsupported service codes are omitted.", rows.distinct())
        } catch (_: SecurityException) { OrganizerContacts("Contacts access revoked", emptyList()) }
        catch (_: Exception) { OrganizerContacts("Contacts unavailable; no number inferred", emptyList()) }
    }

    fun openDialer(context: Context, contact: OrganizerContact, generation: Long): String {
        check(AgentRuntimeGate.isEnabled()) { "UnoOne is disabled" }
        val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", dialNumber(contact.number), null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        require(intent.resolveActivity(context.packageManager) != null) { "No visible dialer handler. Use your phone app manually." }
        ReminderRuntime.reviewedHandoff(context, generation) { context.startActivity(intent) }
        return "Dialer handoff requested for ${contact.number}. No call placed or completion verified."
    }

    @Suppress("DEPRECATION")
    fun mailApps(context: Context): List<OrganizerMailApp> = context.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_SENDTO, "mailto:".toUri()), PackageManager.MATCH_DEFAULT_ONLY)
        .map { OrganizerMailApp(it.loadLabel(context.packageManager).toString().take(80), it.activityInfo.packageName) }
        .distinctBy { it.packageName }.take(12)

    fun openMail(context: Context, app: OrganizerMailApp, generation: Long): String {
        check(AgentRuntimeGate.isEnabled()) { "UnoOne is disabled" }
        val intent = Intent(Intent.ACTION_SENDTO, "mailto:".toUri()).setPackage(app.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        require(intent.resolveActivity(context.packageManager) != null) { "Mail composer is no longer available" }
        ReminderRuntime.reviewedHandoff(context, generation) { context.startActivity(intent) }
        return "Mail composer handoff requested. No account connected here, inbox read, message sent or delivery verified."
    }
}

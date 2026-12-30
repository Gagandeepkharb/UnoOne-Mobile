package com.unoone.agent.phonecontrol

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.provider.CalendarContract
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.MediaStore
import com.unoone.agent.accessibilitycontrol.SelfRecipient
import android.provider.Settings
import com.unoone.agent.core.model.Result
import com.unoone.agent.core.util.InputSanitizer
import com.unoone.agent.core.util.Logger

/**
 * A launch request accepted by Android is not proof that the requested application reached the
 * foreground. The app module uses this exact package set with AccessibilityService observations
 * before it announces success.
 */
data class LaunchAttempt(
    val requestedPackage: String,
    val expectedForegroundPackages: Set<String> = setOf(requestedPackage),
    /** 2026-12-12 self-send lane: the sanitized message WhatsApp is expected to hold as a draft. */
    val prefilledText: String = ""
)

class PhoneControl(private val context: Context) {

    // 2026-11-14 owner cure: like openApp, return a LaunchAttempt so the executor's
    // foreground verification can prove Chrome really appeared — a silently blocked
    // background launch no longer gets reported as "Chrome opened."
    fun openChrome(): Result<LaunchAttempt> {
        return try {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage("com.android.chrome")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            Result.Success(LaunchAttempt("com.android.chrome"))
        } catch (e: Exception) {
            Logger.e("Failed to open Chrome", e)
            Result.Error("Chrome is not installed", e)
        }
    }

    fun searchChrome(searchUrl: String): Result<LaunchAttempt> {
        val clean = ChromeLookup.fromSearchLink(searchUrl) ?: return Result.Error("Invalid Google search.")
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, clean.toUri()).apply {
                setPackage(ChromeLookup.PACKAGE)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
            Result.Success(LaunchAttempt(ChromeLookup.PACKAGE))
        } catch (_: android.content.ActivityNotFoundException) {
            Result.Error("Google Chrome is unavailable. Install or enable Chrome to search. No other browser was used.")
        } catch (_: SecurityException) { Result.Error("Android did not allow Chrome to open.") }
    }

    fun openUrl(url: String): Result<Unit> {
        val sanitizedUrl = sanitizeUrl(url)
            ?: return Result.Error("Invalid or unsafe URL: $url")

        return try {
            val intent = Intent(Intent.ACTION_VIEW, sanitizedUrl.toUri()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            Result.Success(Unit)
        } catch (e: Exception) {
            Logger.e("Failed to open URL", e)
            Result.Error("Cannot open URL", e)
        }
    }

    fun openApp(packageName: String): Result<LaunchAttempt> {
        return try {
            val candidatePackages = if (packageName == "com.whatsapp") {
                listOf("com.whatsapp", "com.whatsapp.w4b")
            } else {
                listOf(packageName)
            }
            val intent = candidatePackages.firstNotNullOfOrNull {
                context.packageManager.getLaunchIntentForPackage(it)
            }
                ?: return Result.Error("App not installed: $packageName")
            val resolvedPackage = intent.component?.packageName
                ?: return Result.Error("App has no launchable activity: $packageName")
            intent.addFlags(RELIABLE_LAUNCH_FLAGS)
            context.startActivity(intent)
            Result.Success(
                LaunchAttempt(
                    requestedPackage = resolvedPackage,
                    expectedForegroundPackages = candidatePackages.toSet()
                )
            )
        } catch (e: Exception) {
            Logger.e("Failed to open app", e)
            Result.Error("Cannot open app", e)
        }
    }

    fun openCalendarInsert(
        title: String,
        startTime: Long,
        endTime: Long,
        description: String? = null,
        location: String? = null
    ): Result<LaunchAttempt> {
        return try {
            val intent = calendarInsertIntent(title, startTime, endTime, description, location)
            val preferredPackages = installedPackages(CALENDAR_PACKAGES)
            preferredPackages.firstOrNull()?.let(intent::setPackage)
            val resolvedPackage = intent.resolveActivity(context.packageManager)?.packageName
                ?: return Result.Error("No installed calendar can create an event")
            context.startActivity(intent)
            Result.Success(
                LaunchAttempt(
                    requestedPackage = resolvedPackage,
                    expectedForegroundPackages = (preferredPackages + resolvedPackage).toSet()
                )
            )
        } catch (e: Exception) {
            Logger.e("Failed to open calendar insert", e)
            Result.Error("Cannot open calendar", e)
        }
    }

    /**
     * Current Google Calendar builds advertise ACTION_INSERT by MIME type. Setting only the event
     * content URI no longer resolves on those builds. Keep the URI and standard event-directory
     * MIME type together so the review screen opens without calendar-write permission.
     */
    internal fun calendarInsertIntent(
        title: String,
        startTime: Long,
        endTime: Long,
        description: String? = null,
        location: String? = null
    ): Intent = Intent(Intent.ACTION_INSERT).apply {
        setDataAndType(CalendarContract.Events.CONTENT_URI, CALENDAR_EVENT_MIME_TYPE)
        putExtra(CalendarContract.Events.TITLE, InputSanitizer.sanitizeForAccessibility(title))
        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startTime)
        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endTime)
        description?.let {
            putExtra(CalendarContract.Events.DESCRIPTION, InputSanitizer.sanitizeForAccessibility(it))
        }
        location?.let {
            putExtra(CalendarContract.Events.EVENT_LOCATION, InputSanitizer.sanitizeForAccessibility(it))
        }
        addFlags(RELIABLE_LAUNCH_FLAGS)
    }

    /** Opens an installed calendar directly, falling back to the platform calendar category. */
    fun openCalendar(): Result<LaunchAttempt> {
        return try {
            val candidates = installedPackages(CALENDAR_PACKAGES)
            val intent = candidates
                .firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) }
                ?: Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_APP_CALENDAR) }
            val resolvedPackage = intent.component?.packageName
                ?: intent.resolveActivity(context.packageManager)?.packageName
                ?: return Result.Error("Calendar is not installed")
            intent.addFlags(RELIABLE_LAUNCH_FLAGS)
            context.startActivity(intent)
            Result.Success(
                LaunchAttempt(
                    requestedPackage = resolvedPackage,
                    expectedForegroundPackages = (candidates + resolvedPackage).toSet()
                )
            )
        } catch (e: Exception) {
            Logger.e("Failed to open calendar", e)
            Result.Error("Calendar is not installed", e)
        }
    }

    fun openCamera(): Result<Unit> {
        return try {
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            Result.Success(Unit)
        } catch (e: Exception) {
            Logger.e("Failed to open camera", e)
            Result.Error("Cannot open camera", e)
        }
    }

    fun openSettings(): Result<Unit> {
        return try {
            val intent = Intent(Settings.ACTION_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            Result.Success(Unit)
        } catch (e: Exception) {
            Logger.e("Failed to open settings", e)
            Result.Error("Cannot open settings", e)
        }
    }

    fun draftEmail(to: String, subject: String, body: String): Result<LaunchAttempt> {
        val safeSubject = InputSanitizer.sanitizeForAccessibility(subject)
        val safeBody = InputSanitizer.sanitize(body)
        return try {
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                // Gmail and several OEM mail clients ignore ACTION_SENDTO extras but honour the
                // RFC-6068 query. Supply both so the visible, reviewable compose draft is populated
                // consistently without ever requesting SEND_EMAIL or sending automatically.
                data = EmailDraftUri.build(to, safeSubject, safeBody)
                if (to.isNotBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(to.trim()))
                putExtra(Intent.EXTRA_SUBJECT, safeSubject)
                putExtra(Intent.EXTRA_TEXT, safeBody)
                if (context.packageManager.getLaunchIntentForPackage("com.google.android.gm") != null) {
                    setPackage("com.google.android.gm")
                }
                addFlags(RELIABLE_LAUNCH_FLAGS)
            }
            val resolvedPackage = intent.resolveActivity(context.packageManager)?.packageName
                ?: return Result.Error("No email application is installed")
            context.startActivity(intent)
            Result.Success(LaunchAttempt(resolvedPackage))
        } catch (e: Exception) {
            Logger.e("Failed to draft email", e)
            Result.Error("Cannot draft email", e)
        }
    }

    fun sendWhatsAppMessage(number: String, message: String): Result<LaunchAttempt> {
        val safeMessage = InputSanitizer.sanitize(message)
        if (safeMessage.isBlank()) return Result.Error("A WhatsApp draft needs a message.")
        // A blank destination deliberately requests the picker. Invalid nonblank input never does.
        val safeNumber = if (number.isBlank()) null else {
            SelfRecipient.normalize(number)
                ?: return Result.Error("Use one full WhatsApp number with country code.")
        }

        return try {
            val whatsappPackage = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
                context.packageManager.getLaunchIntentForPackage(it) != null
            } ?: return Result.Error("WhatsApp is not installed")
            val intent = if (safeNumber != null) {
                val uri = "https://wa.me/$safeNumber?text=${Uri.encode(safeMessage)}".toUri()
                Intent(Intent.ACTION_VIEW, uri).apply {
                    setPackage(whatsappPackage)
                    addFlags(RELIABLE_LAUNCH_FLAGS)
                }
            } else {
                // Contact names are private and ambiguous. Let WhatsApp present its own recipient
                // picker with the message prefilled; never guess or persist a recipient mapping.
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, safeMessage)
                    setPackage(whatsappPackage)
                    addFlags(RELIABLE_LAUNCH_FLAGS)
                }
            }
            context.startActivity(intent)
            Result.Success(LaunchAttempt(whatsappPackage, prefilledText = safeMessage))
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException) throw e
            // Intent exceptions can include the recipient and draft URI.
            Result.Error("Could not open the WhatsApp draft. Check WhatsApp manually.")
        }
    }

    /** A click acknowledgement is not a delivery receipt. Never replay an uncertain click. */
    fun confirmSelfSend(draft: LaunchAttempt, recipient: String, authorized: () -> Boolean, reserve: () -> Boolean): Result<Unit> {
        val service = com.unoone.agent.accessibilitycontrol.UnoOneAccessibilityService.getInstance()
            ?: return Result.Error(ScreenAccess.DISCONNECTED)
        var otherApp = false
        val pressed = service.confirmPrefilledDraftAndSend(draft.requestedPackage, recipient, draft.prefilledText,
            authorized, reserve, onOtherApp = { otherApp = true })
        return if (pressed) Result.Success(Unit)
        else Result.Error(ScreenAccess.refusal(otherApp,
            com.unoone.agent.accessibilitycontrol.UnoOneAccessibilityService.getInstance() === service))
    }

    fun openDialer(number: String? = null): Result<Unit> {
        return try {
            val intent = Intent(Intent.ACTION_DIAL).apply {
                number?.let { data = "tel:${validatePhoneNumber(it) ?: it}".toUri() }
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            Result.Success(Unit)
        } catch (e: Exception) {
            Logger.e("Failed to open dialer", e)
            Result.Error("Cannot open dialer", e)
        }
    }

    fun shareText(text: String): Result<Unit> {
        val safeText = InputSanitizer.sanitize(text)
        return try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, safeText)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            val chooser = Intent.createChooser(intent, "Share via").apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(chooser)
            Result.Success(Unit)
        } catch (e: Exception) {
            Logger.e("Failed to share text", e)
            Result.Error("Cannot share text", e)
        }
    }

    /**
     * Validates and sanitizes a URL. SCHEME ALLOWLIST, not a blacklist: only http(s) may reach
     * the launch path (bare hosts are auto-prepended to https://, so the allowlist covers the
     * legitimate web lane while intent:/market: and any app-specific scheme can never launch
     * from model- or page-supplied text). Limits length to 2048 chars, rejects credentials.
     */
    private fun sanitizeUrl(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.length > 2048) return null

        val lowered = trimmed.lowercase()
        // Any declared scheme that is not http(s) is rejected outright (allowlist, not blacklist
        // — an unrecognized scheme has no legitimate path here).
        val schemeEnd = lowered.indexOf(":")
        if (schemeEnd > 0) {
            val scheme = lowered.take(schemeEnd)
            if (scheme != "http" && scheme != "https") return null
        }

        // Reject URLs with credentials (anti-phishing)
        if (trimmed.contains("@") && !trimmed.startsWith("http")) return null

        // Auto-prepend https:// if no scheme
        return if (lowered.startsWith("http://") || lowered.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    /**
     * Validates a phone number: strips non-digits except leading +,
     * then checks it matches the pattern for international phone numbers.
     */
    fun validatePhoneNumber(number: String): String? {
        val stripped = number.replace(Regex("[^\\d+]"), "")
        return if (stripped.matches(Regex("^\\+?\\d{8,15}$"))) {
            stripped
        } else {
            null
        }
    }

    private fun installedPackages(packages: List<String>): List<String> =
        packages.filter { context.packageManager.getLaunchIntentForPackage(it) != null }

    private companion object {
        const val CONTACTS_DENIED = "Contacts access is required for names. Use the full number instead."
        const val CONTACTS_UNAVAILABLE = "Could not verify contacts. Check the recipient manually."
        const val CALENDAR_EVENT_MIME_TYPE = "vnd.android.cursor.dir/event"
        val CALENDAR_PACKAGES = listOf("com.google.android.calendar", "com.xiaomi.calendar")
        const val RELIABLE_LAUNCH_FLAGS =
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
    }

    /** Read names locally: SQL LIKE treats punctuation as wildcards and misses Unicode variants.
     * Only request phone rows for a single aggregate identity. Never infer a country code. */
    fun resolveContactName(query: String): Result<String> {
        val clean = InputSanitizer.sanitizeForAccessibility(query)
        if (clean.isBlank() || clean != query.trim() || query.length > 500) {
            return Result.Error("Use an unambiguous saved contact name or one full phone number.")
        }
        SelfRecipient.normalize(clean)?.let { return Result.Success(if (clean.startsWith('+')) "+$it" else it) }
        if (clean.none { it.isLetter() }) return Result.Error("Use one full number with country code.")
        if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return Result.Error(CONTACTS_DENIED)

        return try {
            val resolver = context.contentResolver
            val match = ContactRecipient(clean)
            resolver.query(Contacts.CONTENT_URI, arrayOf(Contacts._ID, Contacts.DISPLAY_NAME),
                "${Contacts.HAS_PHONE_NUMBER} = 1", null, null)?.use { rows ->
                while (rows.moveToNext()) {
                    val name = rows.getString(1) ?: continue
                    match.consider(rows.getLong(0), name)
                }
            } ?: return Result.Error(CONTACTS_UNAVAILABLE)
            val id = when (val found = match.contact()) {
                is Result.Success -> found.data
                is Result.Error -> return found
            }
            val numbers = ContactNumbers()
            resolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.NORMALIZED_NUMBER),
                "${Phone.CONTACT_ID} = ?", arrayOf(id.toString()), null)?.use { rows ->
                while (rows.moveToNext()) {
                    if (!match.matches(rows.getString(0).orEmpty())) return Result.Error(CONTACTS_UNAVAILABLE)
                    numbers.consider(rows.getString(1), rows.getString(2))
                }
            } ?: return Result.Error(CONTACTS_UNAVAILABLE)
            numbers.result()
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: SecurityException) {
            Result.Error(CONTACTS_DENIED)
        } catch (_: Exception) {
            Result.Error(CONTACTS_UNAVAILABLE)
        }
    }
}

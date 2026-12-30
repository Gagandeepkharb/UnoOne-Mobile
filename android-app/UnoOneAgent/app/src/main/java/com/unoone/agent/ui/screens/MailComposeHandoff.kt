package com.unoone.agent.ui.screens

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.unoone.agent.organizer.OrganizerHandoffs
import com.unoone.agent.organizer.OrganizerMailApp

internal data class MailAttachment(val uri: Uri, val name: String, val mime: String)

private val localPart = Regex("[A-Za-z0-9_+.-]{1,64}")
private val domainLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
private val unsafeText = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]")

internal data class MailDraft(
    val to: String = "", val subject: String = "", val body: String = "",
    val attachment: MailAttachment? = null
) {
    fun error(): String? {
        val local = to.substringBefore('@')
        val domain = to.substringAfter('@', "").split('.')
        return when {
            to.length > 254 || !localPart.matches(local) || local.startsWith('.') ||
                local.endsWith('.') || ".." in local || domain.size < 2 ||
                domain.any { !domainLabel.matches(it) } -> "Enter one address, like name@example.com."
            subject.isBlank() || subject.length > 240 || unsafeText.containsMatchIn(subject) ->
                "Enter a single-line subject (up to 240 characters)."
            body.isBlank() || body.length > 32000 || '\u0000' in body ->
                "Enter a message (up to 32,000 characters)."
            else -> null
        }
    }
}

private fun Uri.isDocumentContent() = scheme == "content" && !authority.isNullOrBlank()

internal fun MailAttachment.hasReadGrant(context: Context): Boolean = uri.isDocumentContent() &&
    context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
        Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

/** Run off the main thread. Do not copy the file, persist its grant or expose a filesystem path. */
internal fun pickedAttachment(context: Context, uri: Uri): MailAttachment {
    val placeholder = MailAttachment(uri, "Selected document", "application/octet-stream")
    require(placeholder.hasReadGrant(context))
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }?.replace(unsafeText, "")?.take(200)?.takeIf { it.isNotBlank() }
    val mime = resolver.getType(uri)?.takeIf { it.matches(Regex("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")) }
    return placeholder.copy(name = name ?: placeholder.name, mime = mime ?: placeholder.mime)
}

/** Package choices must handle mailto, not just generic file sharing. */
internal fun mailTargets(context: Context, file: MailAttachment?): List<OrganizerMailApp> =
    OrganizerHandoffs.mailApps(context).filter { app ->
        file == null || Intent(Intent.ACTION_SEND).setType(file.mime).setPackage(app.packageName)
            .resolveActivity(context.packageManager) != null
    }

internal fun MailDraft.handoffIntent(target: String): Intent {
    require(target.isNotBlank() && error() == null)
    val file = attachment
    val intent = if (file == null) {
        Intent(Intent.ACTION_SENDTO, "mailto:${Uri.encode(to, "@")}".toUri())
    } else {
        require(file.uri.isDocumentContent())
        Intent(Intent.ACTION_SEND).apply {
            type = file.mime
            putExtra(Intent.EXTRA_STREAM, file.uri)
            clipData = ClipData.newRawUri("Attachment", file.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    return intent.setPackage(target)
        .putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, body)
}

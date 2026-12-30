package com.unoone.agent.conversation

import com.unoone.agent.providers.*
import com.unoone.agent.personal.*
import java.time.LocalDate
import java.time.ZoneId
import java.security.MessageDigest

internal enum class WorkflowKind { MAIL_REPLY, LOCAL_CALENDAR_WRITE, LOCAL_CALENDAR, LOCAL_REMINDER, LOCAL_NOTE }
internal enum class WorkflowCheckpoint { NEEDS_SELECTION, NEEDS_CONNECTION, NEEDS_PERMISSION, NEEDS_CLARIFICATION,
    CONTINUE_REQUIRED, READING, READY_FOR_LOCAL_DRAFT, GENERATING, DRAFT_AVAILABLE, EXACT_REVIEW,
    RESERVED, VERIFIED, SAVED_LOCALLY, NEEDS_RECONCILIATION, STOPPED, UNAVAILABLE }
internal object ConversationPolicy {
    /** Metadata only, explicitly requested by selecting Read & draft. Never store request,
     * sender, subject, account, source body, or generated body in the personal/shared ledger. */
    fun reviewTaskRequest(view: PersonalView, explicitSelection: Boolean): PersonalRequest {
        require(explicitSelection) { "Choose a message explicitly before creating review metadata" }
        require(view.conflicts.isEmpty() && !view.persona.deleted &&
            view.agent.person_id == view.persona.person_id && view.agent.persona_revision == view.persona.revision) {
            "Resolve your Personal agent profile before creating a review task"
        }
        return PersonalRequest(PersonalLedger.id(), view.revision, PersonalAction.CREATE, PersonalLedger.id(),
            "Review a reply to a selected email", "", null, view.replicaId)
    }
    /** Only literal ISO dates/zones start a read; relative/ambiguous language stays clarification. */
    fun requestedCalendarDay(request: String): Pair<String,String>? {
        val match=Regex("^(?:read|check) my calendar(?: (?:on|for))? (\\d{4}-\\d{2}-\\d{2})(?: (UTC|[A-Za-z_]+/[A-Za-z_/]+))?[.!]?$",RegexOption.IGNORE_CASE).matchEntire(request.trim()) ?: return null
        val (date,zone)=match.destructured
        return runCatching { LocalDate.parse(date).toString() to ZoneId.of(zone.ifBlank { ZoneId.systemDefault().id }).id }.getOrNull()
    }

    data class RequestedReminder(val title: String, val date: String, val time: String, val zone: String)
    fun requestedReminder(request: String): RequestedReminder? {
        val match=Regex("^remind me (?:to )?(.+?) on (\\d{4}-\\d{2}-\\d{2}) at (\\d{2}:\\d{2})(?: ([A-Za-z_]+/[A-Za-z_/]+|UTC))?[.!]?$",RegexOption.IGNORE_CASE).matchEntire(request.trim()) ?: return null
        val (title,date,time,zone)=match.destructured
        return runCatching {
            LocalDate.parse(date); java.time.LocalTime.parse(time)
            RequestedReminder(title,date,time,ZoneId.of(zone.ifBlank { ZoneId.systemDefault().id }).id)
        }.getOrNull()
    }
    fun label(checkpoint: WorkflowCheckpoint): String = when(checkpoint) {
        WorkflowCheckpoint.NEEDS_SELECTION -> "Choose a message"
        WorkflowCheckpoint.NEEDS_CONNECTION -> "Google connection needed"
        WorkflowCheckpoint.NEEDS_PERMISSION -> "Calendar access needed"
        WorkflowCheckpoint.NEEDS_CLARIFICATION -> "Review details"
        WorkflowCheckpoint.CONTINUE_REQUIRED -> "Ready when you continue"
        WorkflowCheckpoint.READING -> "Reading selected information"
        WorkflowCheckpoint.READY_FOR_LOCAL_DRAFT -> "Source ready"
        WorkflowCheckpoint.GENERATING -> "Drafting on this device"
        WorkflowCheckpoint.DRAFT_AVAILABLE -> "Review your draft"
        WorkflowCheckpoint.EXACT_REVIEW -> "Your approval needed"
        WorkflowCheckpoint.RESERVED -> "Action in progress — do not retry"
        WorkflowCheckpoint.VERIFIED -> "Provider result verified"
        WorkflowCheckpoint.SAVED_LOCALLY -> "Saved on this device"
        WorkflowCheckpoint.NEEDS_RECONCILIATION -> "Outcome uncertain — check receipt"
        WorkflowCheckpoint.STOPPED -> "Stopped"
        WorkflowCheckpoint.UNAVAILABLE -> "Needs your attention"
    }
    fun digest(values: List<String>): String = MessageDigest.getInstance("SHA-256")
        .digest(values.joinToString("") { "${it.toByteArray().size}:$it" }.toByteArray()).joinToString("") { "%02x".format(it) }
    fun sourceDigest(s: ProviderMailContent.Selected) = digest(listOf(s.account,s.folder,s.id,s.thread,s.messageId,s.references,s.from,s.subject,s.body,s.partial.toString()))
    fun boundedUtf8(s: String, max: Int): String {
        var end = 0; var count = 0
        while(end < s.length) {
            val cp = s.codePointAt(end); val size = String(Character.toChars(cp)).toByteArray().size
            if(count + size > max) break
            count += size; end += Character.charCount(cp)
        }
        return s.substring(0,end)
    }
    fun boundedSource(s: ProviderMailContent.Selected): ProviderMailContent.Selected {
        val body = boundedUtf8(s.body, 6000)
        val subject = boundedUtf8(s.subject, 512)
        return s.copy(body=body, subject=subject, partial=s.partial || body != s.body || subject != s.subject)
    }
    /** Pure restoration/return reducer: no side effects and never resumes a pending action. */
    fun restored(checkpoint: WorkflowCheckpoint): WorkflowCheckpoint = when(checkpoint) {
        WorkflowCheckpoint.RESERVED, WorkflowCheckpoint.NEEDS_RECONCILIATION -> WorkflowCheckpoint.NEEDS_RECONCILIATION
        WorkflowCheckpoint.VERIFIED, WorkflowCheckpoint.SAVED_LOCALLY -> checkpoint
        WorkflowCheckpoint.STOPPED -> checkpoint
        else -> WorkflowCheckpoint.CONTINUE_REQUIRED
    }
    fun returned(matchesNonce: Boolean, current: WorkflowCheckpoint): WorkflowCheckpoint =
        if(matchesNonce && current !in setOf(WorkflowCheckpoint.RESERVED, WorkflowCheckpoint.NEEDS_RECONCILIATION, WorkflowCheckpoint.VERIFIED, WorkflowCheckpoint.SAVED_LOCALLY, WorkflowCheckpoint.STOPPED)) WorkflowCheckpoint.CONTINUE_REQUIRED else current
    fun inspectedReservation(status: CommitStatus?, verifiedReceipt: Boolean): String = when(status) {
        CommitStatus.PREPARED, CommitStatus.REJECTED -> "REJECTED_NO_DISPATCH"
        CommitStatus.VERIFIED -> if(verifiedReceipt) "VERIFIED" else "NEEDS_RECONCILIATION"
        else -> "NEEDS_RECONCILIATION"
    }
    fun dependencySatisfied(required: Boolean, statuses: List<String>): Boolean = !required || "VERIFIED" in statuses
    fun acceptsCorrelation(thread: String, activeThread: String?, revision: Long, currentRevision: Long) =
        thread == activeThread && revision == currentRevision
    /** A reply-topic match opens a card, not inbox-read authority. Only an imperative
     * inbox-read request may start the bounded read without the separate Show inbox button. */
    fun explicitInboxRead(text: String): Boolean = Regex(
        "^(?:please )?(?:show|read|check) my (?:(?:google|gmail) )?(?:inbox|mail|email|messages)(?: please)?[.!]?$",
        RegexOption.IGNORE_CASE).matches(text.trim())
    fun routes(text: String): WorkflowKind? {
        val t = text.trim().lowercase()
        return when {
            (t.startsWith("compose a note") || t.startsWith("draft a note") || t.startsWith("make a checklist") || t.startsWith("compose a checklist")) -> WorkflowKind.LOCAL_NOTE
            com.unoone.agent.calendar.NativeCalendarPolicy.explicitWrite(text) -> WorkflowKind.LOCAL_CALENDAR_WRITE
            explicitInboxRead(text) -> WorkflowKind.MAIL_REPLY
            Regex("\\b(reply|respond|draft)\\b").containsMatchIn(t) && Regex("\\b(mail|email|message)\\b").containsMatchIn(t) -> WorkflowKind.MAIL_REPLY
            t.startsWith("read my calendar") || t.startsWith("check my calendar") -> WorkflowKind.LOCAL_CALENDAR
            // The natural-language reminder service owns ordinary reminders, including
            // event triggers and snooze. It explicitly excludes the ISO review form.
            t.startsWith("remind me") && com.unoone.agent.life.Keeper.parse(text) != null -> null
            t.startsWith("remind me") || t.startsWith("follow up") -> WorkflowKind.LOCAL_REMINDER
            else -> null
        }
    }
}

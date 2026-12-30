package com.unoone.agent.calendar

import java.security.MessageDigest
import java.time.*
import java.util.UUID

internal data class NativeCalendar(val id: Long, val name: String, val account: String, val accountType: String, val access: Int)
internal data class CalendarFields(val title: String, val start: Long, val end: Long, val zone: String) {
    fun validate() {
        require(title.isNotBlank() && title.length <= 160 && !title.any { it == '\u0000' })
        ZoneId.of(zone)
        require(start >= 0 && end > start && end - start <= 7 * 86400000L)
    }
    fun display() = "$title\n${Instant.ofEpochMilli(start).atZone(ZoneId.of(zone))}\n→ ${Instant.ofEpochMilli(end).atZone(ZoneId.of(zone))}\nZone: $zone"
}
/** Exact public-column snapshot. Never an executable instruction or model-owned target. */
internal data class NativeEvent(val id: Long, val calendarId: Long, val fields: CalendarFields, val snapshot: Map<String, String?>)
internal data class CalendarCaller(val workflow: String, val thread: String, val revision: Long, val generation: Long)
internal data class CalendarReview(val operation: String, val caller: CalendarCaller, val calendar: NativeCalendar,
    val fields: CalendarFields, val original: NativeEvent?, val prepared: Long,
    val origin: com.unoone.agent.conversation.ReviewSession = com.unoone.agent.conversation.ReviewSession.capture()) {
    val digest: String get() = NativeCalendarPolicy.digest(buildList {
        addAll(listOf(operation,caller.workflow,caller.thread,caller.revision.toString(),caller.generation.toString(),
            calendar.id.toString(),calendar.name,calendar.account,calendar.accountType,calendar.access.toString(),
            fields.title,fields.start.toString(),fields.end.toString(),fields.zone,prepared.toString(),origin.epoch.toString(),origin.vault.orEmpty()))
        add(if(original==null) "CREATE" else "UPDATE")
        original?.let { event ->
            add(event.id.toString()); add(event.calendarId.toString())
            event.snapshot.toSortedMap().forEach { (key,value) -> add(key); add(if(value==null) "NULL" else "VALUE"); add(value.orEmpty()) }
        }
    })
}
internal sealed interface NativeCalendarResult {
    data class ProbeVerified(val operationId: String, val eventUri: String, val identity: String): NativeCalendarResult
    data class ProbeInspection(val operationId: String, val eventUri: String, val exactOriginal: Boolean, val qualifiedReceipt: Boolean): NativeCalendarResult
    data class NativeRecordVerified(val operationId: String, val eventUri: String): NativeCalendarResult
    /** A page handoff, if used by another route, must never be confused with provider verification. */
    data class PageHandoff(val detail: String): NativeCalendarResult
    data class Uncertain(val operationId: String, val eventUri: String?): NativeCalendarResult
}
internal data class CalendarSlot(val start: Long, val end: Long)
internal sealed interface CalendarAvailability {
    data class Scoped(val calendar: NativeCalendar, val from: Long, val until: Long, val observed: Long,
        val conflicts: List<CalendarSlot>, val suggestions: List<CalendarSlot>): CalendarAvailability
    data class Unknown(val reason: String): CalendarAvailability
}
internal object NativeCalendarPolicy {
    const val TTL = 300000L
    const val MAX_ROWS = 500
    fun explicitWrite(text: String) = Regex("^(?:please )?(?:(?:create|add|update|edit) (?:a |an |the )?calendar event|schedule (?:a |the )?meeting)(?:\\s|$)",RegexOption.IGNORE_CASE).containsMatchIn(text.trim())
    fun parse(title: String, start: String, end: String, zone: String): CalendarFields {
        val z=ZoneId.of(zone)
        fun instant(input: String): Long {
            val local=LocalDateTime.parse(input)
            val offsets=z.rules.getValidOffsets(local)
            require(offsets.size==1) { "DST gap/overlap: choose an unambiguous local time" }
            return local.toInstant(offsets.single()).toEpochMilli()
        }
        return CalendarFields(title.trim(),instant(start),instant(end),z.id).also { it.validate() }
    }
    fun review(caller: CalendarCaller, calendar: NativeCalendar, fields: CalendarFields, original: NativeEvent?, now: Long): CalendarReview {
        require(caller.workflow.isNotBlank() && caller.thread.isNotBlank()); fields.validate()
        require(calendar.access >= 500 && calendar.id >= 0)
        require(original==null || original.calendarId==calendar.id)
        return CalendarReview(UUID.randomUUID().toString(),caller,calendar,fields,original,now)
    }
    fun requireCurrent(review: CalendarReview, caller: CalendarCaller, digest: String, now: Long) {
        review.origin.requireCurrent()
        require(review.caller==caller && review.digest==digest && now-review.prepared in 0 until TTL)
        review.fields.validate()
    }
    fun digest(values: List<String>) = MessageDigest.getInstance("SHA-256").digest(values.joinToString("") { "${it.toByteArray().size}:$it" }.toByteArray()).joinToString("") { "%02x".format(it) }
    fun availability(calendar: NativeCalendar, from: Long, until: Long, start: Long, end: Long, busy: List<CalendarSlot>, observed: Long): CalendarAvailability.Scoped {
        require(until>from && until-from<=7*86400000L && start>=from && end<=until && end>start)
        require(busy.size<=MAX_ROWS && busy.all { it.end>it.start })
        val sorted=busy.sortedBy { it.start }
        val conflicts=sorted.filter { it.start<end && it.end>start }
        val duration=end-start; val suggestions=mutableListOf<CalendarSlot>(); var cursor=from
        for(slot in sorted) {
            val stop=minOf(slot.start,until)
            if(stop-cursor>=duration && suggestions.size<5) suggestions+=CalendarSlot(cursor,cursor+duration)
            cursor=maxOf(cursor,slot.end)
        }
        if(until-cursor>=duration && suggestions.size<5) suggestions+=CalendarSlot(cursor,cursor+duration)
        return CalendarAvailability.Scoped(calendar,from,until,observed,conflicts,suggestions)
    }
}

package com.unoone.agent.conversation

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.*

/** One explicit day, at most 50 rows; no notification or unrelated organizer source read. */
internal object CalendarNativeRead {
    fun read(context: Context, date: String, zone: String, checkActive: () -> Unit): String {
        checkActive()
        check(ContextCompat.checkSelfPermission(context,Manifest.permission.READ_CALENDAR)==PackageManager.PERMISSION_GRANTED)
        val day=LocalDate.parse(date); val z=ZoneId.of(zone)
        val start=day.atStartOfDay(z); val end=day.plusDays(1).atStartOfDay(z)
        val uri=CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this,start.toInstant().toEpochMilli()); ContentUris.appendId(this,end.toInstant().toEpochMilli())
        }.build()
        val cursor=context.contentResolver.query(uri,arrayOf("title","begin","end","allDay"),null,null,"begin ASC")
            ?: return "No calendar cursor. Availability unknown."
        val lines=mutableListOf<String>(); var partial=false
        cursor.use {
            while(it.moveToNext()) {
                checkActive()
                if(lines.size==50) { partial=true; break }
                check(!it.isNull(1) && !it.isNull(2) && it.getLong(2)>it.getLong(1))
                lines += "${it.getString(0).orEmpty().take(160)} · ${Instant.ofEpochMilli(it.getLong(1)).atZone(z)} – ${Instant.ofEpochMilli(it.getLong(2)).atZone(z)}${if(it.getInt(3)==1) " (all day)" else ""}"
            }
        }
        checkActive()
        return "Reviewed day: $start – $end\n" + if(lines.isEmpty()) "No events returned; synced coverage and availability are unknown."
            else lines.joinToString("\n") + if(partial) "\nPartial: first 50 only. Remaining availability unknown." else "\nVisible calendars only; not a guarantee all calendars are synced."
    }
}

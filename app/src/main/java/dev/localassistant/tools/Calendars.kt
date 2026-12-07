package dev.localassistant.tools

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import java.util.TimeZone

/** A calendar events can be written to, as a sync app such as DAVx⁵ or Google's own puts it on the phone. */
data class CalendarChoice(val id: Long, val name: String, val account: String)

/**
 * Writes events straight into a calendar on the phone. Calendar apps that keep their events in
 * the cloud, such as Notion Calendar, accept no event from another app; they show the account's
 * calendar, and that calendar reaches the phone through a sync app, so writing there reaches them.
 */
class CalendarStore(private val context: Context) {

    fun hasPermission() = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Calendars the user can add events to, the account's own one first. */
    fun writable(): List<CalendarChoice> {
        if (!hasPermission()) return emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.OWNER_ACCOUNT,
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${CalendarContract.Calendars.VISIBLE} = 1"
        val args = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
        val found = mutableListOf<Pair<CalendarChoice, Boolean>>()
        runCatching {
            context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, selection, args, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1).orEmpty()
                    val account = cursor.getString(2).orEmpty()
                    val primary = name == account || cursor.getString(3) == name
                    found += CalendarChoice(cursor.getLong(0), name.ifEmpty { account }, account) to primary
                }
            }
        }.onFailure { Log.w(TAG, "Could not list calendars", it) }
        return found.sortedByDescending { it.second }.map { it.first }
    }

    /** Adds the event with an alert [alertMinutes] before it; returns false when it could not. */
    fun insert(calendarId: Long, title: String, startMillis: Long, endMillis: Long, alertMinutes: Int): Boolean {
        if (!hasPermission()) return false
        return runCatching {
            val event = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.DTSTART, startMillis)
                put(CalendarContract.Events.DTEND, endMillis)
                put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                put(CalendarContract.Events.HAS_ALARM, 1)
            }
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, event) ?: return false
            val eventId = uri.lastPathSegment?.toLongOrNull() ?: return false
            context.contentResolver.insert(
                CalendarContract.Reminders.CONTENT_URI,
                ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, eventId)
                    put(CalendarContract.Reminders.MINUTES, alertMinutes)
                    put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                },
            )
            true
        }.getOrElse {
            Log.w(TAG, "Could not add the event", it)
            false
        }
    }

    private companion object {
        const val TAG = "CalendarStore"
    }
}

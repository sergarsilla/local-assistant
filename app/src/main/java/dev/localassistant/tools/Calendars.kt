package dev.localassistant.tools

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import android.util.Log
import java.util.TimeZone

/** A calendar events can be written to, as a sync app such as DAVx⁵ or Google's own puts it on the phone. */
data class CalendarChoice(val id: Long, val name: String, val account: String)

/** An event as the calendar holds it, which is what gets reported to the user. */
data class StoredEvent(val id: Long, val title: String, val startMillis: Long, val allDay: Boolean = false)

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
        val projection = arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.OWNER_ACCOUNT)
        val selection = "${Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${Calendars.VISIBLE} = 1"
        val found = mutableListOf<Pair<CalendarChoice, Boolean>>()
        attempt("list calendars") {
            context.contentResolver
                .query(Calendars.CONTENT_URI, projection, selection, arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), null)
                ?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1).orEmpty()
                        val account = cursor.getString(2).orEmpty()
                        val primary = name == account || cursor.getString(3) == name
                        found += CalendarChoice(cursor.getLong(0), name.ifEmpty { account }, account) to primary
                    }
                }
        }
        return found.sortedByDescending { it.second }.map { it.first }
    }

    /** Adds an event with an alert [alertMinutes] before it and returns its row, or null when it was refused. */
    fun insert(calendarId: Long, title: String, startMillis: Long, minutes: Int, alertMinutes: Int, rule: String? = null): Long? {
        if (!hasPermission()) return null
        return attempt("add the event") {
            val event = ContentValues().apply {
                put(Events.CALENDAR_ID, calendarId)
                put(Events.TITLE, title)
                put(Events.DTSTART, startMillis)
                // The provider wants a length instead of an end for events that repeat.
                if (rule == null) {
                    put(Events.DTEND, startMillis + minutes * MINUTE)
                } else {
                    put(Events.DURATION, "PT${minutes}M")
                    put(Events.RRULE, rule)
                }
                put(Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                put(Events.HAS_ALARM, 1)
            }
            val id = context.contentResolver.insert(Events.CONTENT_URI, event)?.lastPathSegment?.toLongOrNull() ?: return null
            context.contentResolver.insert(
                Reminders.CONTENT_URI,
                ContentValues().apply {
                    put(Reminders.EVENT_ID, id)
                    put(Reminders.MINUTES, alertMinutes)
                    put(Reminders.METHOD, Reminders.METHOD_ALERT)
                },
            )
            id
        }
    }

    /** The event as it stands now, or null when it is gone or marked for deletion. */
    fun read(id: Long): StoredEvent? {
        if (!hasPermission()) return null
        return attempt("read the event") {
            context.contentResolver.query(
                ContentUris.withAppendedId(Events.CONTENT_URI, id),
                arrayOf(Events._ID, Events.TITLE, Events.DTSTART, Events.ALL_DAY),
                "${Events.DELETED} = 0", null, null,
            )?.use { if (it.moveToFirst()) StoredEvent(it.getLong(0), it.getString(1).orEmpty(), it.getLong(2), it.getInt(3) == 1) else null }
        }
    }

    /** Returns whether the event is really gone afterwards. */
    fun delete(id: Long): Boolean {
        if (!hasPermission()) return false
        attempt("delete the event") { context.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null) }
        return read(id) == null
    }

    /** Returns whether the event starts at [startMillis] afterwards. */
    fun move(id: Long, startMillis: Long, minutes: Int): Boolean {
        if (!hasPermission()) return false
        attempt("move the event") {
            val times = ContentValues().apply {
                put(Events.DTSTART, startMillis)
                put(Events.DTEND, startMillis + minutes * MINUTE)
            }
            context.contentResolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, id), times, null, null)
        }
        return read(id)?.startMillis == startMillis
    }

    /** What happens between two moments, repeats included, in order; null when the calendar cannot be read. */
    fun between(fromMillis: Long, toMillis: Long): List<StoredEvent>? {
        if (!hasPermission()) return null
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, fromMillis)
            ContentUris.appendId(it, toMillis)
        }.build()
        return attempt("list events") {
            context.contentResolver.query(
                uri, arrayOf(Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.ALL_DAY),
                "${Calendars.VISIBLE} = 1", null, "${Instances.BEGIN} ASC",
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(StoredEvent(cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getLong(2), cursor.getInt(3) == 1))
                    }
                }
            }
        }
    }

    private inline fun <T> attempt(what: String, work: () -> T): T? =
        runCatching(work).onFailure { Log.w(TAG, "Could not $what", it) }.getOrNull()

    private companion object {
        const val TAG = "CalendarStore"
        const val MINUTE = 60_000L
    }
}

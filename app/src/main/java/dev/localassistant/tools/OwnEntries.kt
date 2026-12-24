package dev.localassistant.tools

import android.content.Context
import dev.localassistant.commands.EntryKind
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** An alarm, reminder or event this app created, which is all it will ever change or remove. */
data class OwnEntry(
    val kind: EntryKind,
    val title: String?,
    val at: LocalDateTime,
    val days: Set<DayOfWeek> = emptySet(),
    /** The calendar row, for reminders and events. */
    val eventId: Long? = null,
    /** The clock app's label, for alarms: the only handle it offers on them. */
    val label: String? = null,
)

/** Remembers what the assistant created, newest last. */
class OwnEntries(context: Context) {
    private val prefs = context.getSharedPreferences("own_entries", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<OwnEntry> {
        val array = JSONArray(prefs.getString(KEY, null) ?: return emptyList())
        return (0 until array.length()).mapNotNull { runCatching { read(array.getJSONObject(it)) }.getOrNull() }
    }

    @Synchronized
    fun add(entry: OwnEntry) {
        val yesterday = LocalDateTime.now().minusDays(1)
        save(all().filter { it != entry && (it.days.isNotEmpty() || it.at.isAfter(yesterday)) } + entry)
    }

    @Synchronized
    fun remove(entry: OwnEntry) = save(all() - entry)

    private fun save(entries: List<OwnEntry>) {
        prefs.edit().putString(KEY, JSONArray(entries.map(::write)).toString()).apply()
    }

    private fun write(entry: OwnEntry) = JSONObject()
        .put("kind", entry.kind.name)
        .put("title", entry.title)
        .put("at", entry.at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
        .put("days", JSONArray(entry.days.map { it.value }))
        .put("event", entry.eventId)
        .put("label", entry.label)

    private fun read(json: JSONObject): OwnEntry {
        val days = json.getJSONArray("days")
        return OwnEntry(
            kind = EntryKind.valueOf(json.getString("kind")),
            title = json.optString("title").ifEmpty { null },
            at = LocalDateTime.ofInstant(Instant.ofEpochMilli(json.getLong("at")), ZoneId.systemDefault()),
            days = (0 until days.length()).map { DayOfWeek.of(days.getInt(it)) }.toSet(),
            eventId = if (json.has("event")) json.getLong("event") else null,
            label = json.optString("label").ifEmpty { null },
        )
    }

    private companion object {
        const val KEY = "entries"
    }
}

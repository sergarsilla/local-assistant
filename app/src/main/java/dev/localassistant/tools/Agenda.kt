package dev.localassistant.tools

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.util.Log
import dev.localassistant.commands.Draft
import dev.localassistant.commands.EntryKind
import dev.localassistant.commands.SpokenMoment
import dev.localassistant.commands.SpokenText
import dev.localassistant.commands.Target
import dev.localassistant.commands.Titles
import dev.localassistant.commands.When
import dev.localassistant.commands.WhenParser
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** What to tell the user, and a step left for them when the phone has no calendar to write to. */
class AgendaReply(val text: String, val done: Boolean, val form: Intent? = null)

/**
 * Sets, lists, moves and removes alarms, timers, reminders and events. Every sentence it returns
 * is written from what the calendar or the clock holds afterwards, never from what was asked.
 */
class Agenda(
    private val context: Context,
    private val launcher: ActivityLauncher,
    private val calendars: CalendarStore,
    private val preferences: AppPreferences,
    private val own: OwnEntries = OwnEntries(context),
) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    /** What [draft] will set, in a few words, to be read before agreeing to it. */
    fun describe(draft: Draft, now: LocalDateTime, spanish: Boolean): String {
        val moment = when (val moment = draft.moment) {
            is When.At -> SpokenMoment.of(moment.moment, now, spanish)
            is When.In -> SpokenText.spokenDuration(moment.seconds, spanish)
            is When.Repeating -> SpokenMoment.of(moment, spanish)
            else -> ""
        }
        return listOfNotNull(draft.title, moment).joinToString(" · ")
    }

    /** [draft] must have no gap. */
    fun add(draft: Draft, now: LocalDateTime, spanish: Boolean): AgendaReply {
        val moment = draft.moment
        if (draft.kind == EntryKind.ALARM) {
            return when (moment) {
                is When.In -> if (moment.seconds < 60) timer(moment.seconds, draft.title, spanish) else alarm(now.plusSeconds(moment.seconds.toLong()).ceilToMinute(), emptySet(), draft.title, now, spanish)
                is When.Repeating -> alarm(moment.nextAfter(now), moment.days, draft.title, now, spanish)
                is When.At -> if (moment.moment.isAfter(now.plusDays(1))) {
                    val title = draft.title ?: if (spanish) "Alarma" else "Alarm"
                    calendar(title, moment.moment, null, isReminder = true, now, spanish).let { reply ->
                        if (!reply.done) reply else AgendaReply(
                            (if (spanish) "El Reloj solo admite alarmas para las próximas 24 horas. " else "The clock only takes alarms for the next 24 hours. ") + reply.text,
                            true,
                        )
                    }
                } else {
                    alarm(moment.moment, emptySet(), draft.title, now, spanish)
                }
                else -> error("an alarm without a time")
            }
        }
        return when (moment) {
            // Within a day the clock's countdown rings by itself, whatever calendar app there is.
            is When.In -> if (moment.seconds <= MAX_TIMER_SECONDS) {
                timer(moment.seconds, draft.title, spanish)
            } else {
                calendar(draft.title.orEmpty(), now.plusSeconds(moment.seconds.toLong()), null, true, now, spanish)
            }
            is When.At -> calendar(draft.title.orEmpty(), moment.moment, null, draft.kind == EntryKind.REMINDER, now, spanish)
            is When.Repeating -> calendar(draft.title.orEmpty(), moment.nextAfter(now), moment, draft.kind == EntryKind.REMINDER, now, spanish)
            else -> error("an entry without a time")
        }
    }

    private fun timer(seconds: Int, title: String?, spanish: Boolean): AgendaReply {
        val length = SpokenText.spokenDuration(seconds, spanish)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { title?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
        if (!launch(intent)) return failed(if (spanish) "El Reloj no ha aceptado el temporizador." else "The clock did not take the timer.")
        val about = title?.let { " · $it" }.orEmpty()
        return done(if (spanish) "Temporizador de $length en marcha$about." else "Timer set for $length$about.")
    }

    private fun alarm(at: LocalDateTime, days: Set<DayOfWeek>, title: String?, now: LocalDateTime, spanish: Boolean): AgendaReply {
        val label = title ?: "%s %d:%02d".format(if (spanish) "Asistente" else "Assistant", at.hour, at.minute)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, at.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, at.minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        // The clock counts days from Sunday = 1.
        if (days.isNotEmpty()) intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days.map { it.value % 7 + 1 }))
        val refused = if (spanish) "El Reloj no ha puesto la alarma. Ponla tú desde la app Reloj." else "The clock did not set the alarm. Set it in the Clock app."
        if (!launch(intent)) return failed(refused)
        val spoken = if (days.isEmpty()) SpokenMoment.of(at, now, spanish) else SpokenMoment.of(When.Repeating(days, at.toLocalTime()), spanish)
        val entry = OwnEntry(EntryKind.ALARM, title, at, days, label = label)
        // The phone only tells which alarm rings next, so one behind an earlier alarm cannot be checked.
        poll(CLOCK_TIMEOUT_MS) { true.takeIf { nextAlarm() == at } }
        val next = nextAlarm()
        return when {
            next == at -> {
                own.add(entry)
                done(if (spanish) "Alarma puesta para $spoken." else "Alarm set: $spoken.")
            }
            next != null && next.isBefore(at) -> {
                own.add(entry)
                done(
                    if (spanish) "Le he pedido al Reloj una alarma para $spoken. No puedo comprobarla porque antes suena otra."
                    else "I asked the clock for an alarm: $spoken. I can't check it because another one rings first.",
                )
            }
            else -> failed(refused)
        }
    }

    private fun calendar(title: String, at: LocalDateTime, repeating: When.Repeating?, isReminder: Boolean, now: LocalDateTime, spanish: Boolean): AgendaReply {
        val minutes = if (isReminder) REMINDER_MINUTES else EVENT_MINUTES
        val target = calendars.writable().let { all -> all.firstOrNull { it.id == preferences.calendarId.value } ?: all.firstOrNull() }
        if (target == null) {
            val form = Intent(Intent.ACTION_INSERT)
                .setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, title)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, at.millis())
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, at.millis() + minutes * 60_000L)
                .apply { repeating?.let { putExtra(CalendarContract.Events.RRULE, ruleOf(it.days)) } }
            return AgendaReply(
                if (spanish) "No puedo escribir en ningún calendario del móvil. Confírmalo y guárdalo tú en la app de calendario."
                else "There is no calendar on the phone I can write to. Confirm it and save it in the calendar app.",
                done = false, form = form,
            )
        }
        val id = calendars.insert(target.id, title, at.millis(), minutes, if (isReminder) 0 else EVENT_ALERT_MINUTES, repeating?.let { ruleOf(it.days) })
        val stored = id?.let(calendars::read)
            ?: return failed(if (spanish) "El calendario ${target.name} no ha guardado «$title»." else "The calendar ${target.name} did not save “$title”.")
        val start = stored.start()
        own.add(OwnEntry(if (isReminder) EntryKind.REMINDER else EntryKind.EVENT, stored.title, start, repeating?.days.orEmpty(), eventId = id))
        val spoken = repeating?.let { SpokenMoment.of(it, spanish) } ?: SpokenMoment.of(start, now, spanish)
        return done(if (spanish) "Apuntado en tu calendario para $spoken: ${stored.title}." else "Added to your calendar $spoken: ${stored.title}.")
    }

    /** The entries of the assistant's own that [target] can mean, as they stand now. */
    fun find(target: Target, now: LocalDateTime): List<OwnEntry> {
        val current = own.all().mapNotNull { refreshed(it, now) }
        if (target.last) return listOfNotNull(current.lastOrNull())
        val hint = WhenParser.hint(target.words, now)
        val wanted = Titles.words(target.words.filterIndexed { i, _ -> hint.rest[i] })
        return current.filter { entry ->
            (target.kind == null || target.kind == entry.kind || (target.kind != EntryKind.ALARM && entry.kind != EntryKind.ALARM)) &&
                (hint.date == null || hint.date == entry.at.toLocalDate() || hint.date.dayOfWeek in entry.days) &&
                (hint.hours == null || (entry.at.hour in hint.hours && entry.at.minute == hint.minute)) &&
                wanted.all { word -> Titles.words(entry.title.orEmpty()).any { it.startsWith(word.take(STEM)) } }
        }
    }

    fun describe(entry: OwnEntry, now: LocalDateTime, spanish: Boolean): String {
        val name = entry.title ?: if (spanish) "Alarma" else "Alarm"
        val spoken = if (entry.days.isEmpty()) SpokenMoment.of(entry.at, now, spanish) else SpokenMoment.of(When.Repeating(entry.days, entry.at.toLocalTime()), spanish)
        return "$name · $spoken"
    }

    fun delete(entry: OwnEntry, now: LocalDateTime, spanish: Boolean): AgendaReply {
        val name = describe(entry, now, spanish)
        if (entry.eventId != null) {
            if (!calendars.delete(entry.eventId)) return failed(if (spanish) "El calendario no me ha dejado borrarlo: $name." else "The calendar did not let me remove it: $name.")
            own.remove(entry)
            return done(if (spanish) "Borrado del calendario: $name." else "Removed from the calendar: $name.")
        }
        if (entry.days.isNotEmpty()) return showAlarms(spanish)
        if (!dismiss(entry)) return failed(if (spanish) "El Reloj no ha quitado la alarma: $name. Quítala tú en la app Reloj." else "The clock did not remove the alarm: $name. Remove it in the Clock app.")
        own.remove(entry)
        return done(if (spanish) "Alarma quitada: $name." else "Alarm removed: $name.")
    }

    fun move(entry: OwnEntry, to: LocalDateTime, now: LocalDateTime, spanish: Boolean): AgendaReply {
        if (entry.days.isNotEmpty()) return if (entry.kind == EntryKind.ALARM) showAlarms(spanish) else {
            failed(if (spanish) "Se repite, y eso solo lo puedes cambiar en tu app de calendario." else "It repeats, and that can only be changed in your calendar app.")
        }
        if (entry.eventId != null) {
            val minutes = if (entry.kind == EntryKind.REMINDER) REMINDER_MINUTES else EVENT_MINUTES
            if (!calendars.move(entry.eventId, to.millis(), minutes)) return failed(if (spanish) "El calendario no me ha dejado cambiarlo." else "The calendar did not let me change it.")
            own.remove(entry)
            val moved = entry.copy(at = calendars.read(entry.eventId)?.start() ?: to)
            own.add(moved)
            return done(if (spanish) "Cambiado: ${describe(moved, now, true)}." else "Changed: ${describe(moved, now, false)}.")
        }
        // The new one first: if the clock refuses it, the old alarm still rings.
        val added = add(Draft(EntryKind.ALARM, entry.title, When.At(to)), now, spanish)
        if (!added.done) return added
        if (!dismiss(entry)) return done(added.text + if (spanish) " La de antes sigue puesta: quítala en el Reloj." else " The earlier one is still set: remove it in the Clock.")
        own.remove(entry)
        // With the old one gone, the new one may now be the next to ring, and so can be checked.
        val spoken = SpokenMoment.of(to, now, spanish)
        return if (nextAlarm() == to) done(if (spanish) "Alarma cambiada para $spoken." else "Alarm moved: $spoken.") else added
    }

    fun list(kind: EntryKind?, dayWords: String, now: LocalDateTime, spanish: Boolean): AgendaReply {
        if (kind == EntryKind.ALARM) return done(listAlarms(now, spanish))
        if (kind == EntryKind.TIMER) {
            launch(Intent(AlarmClock.ACTION_SHOW_TIMERS), leavesPanel = true)
            return done(if (spanish) "Te abro los temporizadores del Reloj." else "Opening the Clock's timers.")
        }
        val date = WhenParser.hint(dayWords, now).date
        val from = if (date == null || date == now.toLocalDate()) now else date.atStartOfDay()
        val to = (date?.plusDays(1) ?: now.toLocalDate().plusDays(LIST_DAYS)).atStartOfDay()
        val events = calendars.between(from.millis(), to.millis())
            ?: return failed(if (spanish) "No puedo leer tu calendario: permítelo en Ajustes, en Permisos." else "I can't read your calendar: allow it in Settings, under Permissions.")
        val dayName = date?.let { SpokenMoment.day(it.atStartOfDay(), now, spanish).trimEnd(',') }
        if (events.isEmpty()) {
            return done(
                when {
                    spanish -> if (dayName != null) "No tienes nada apuntado ${dayName}." else "No tienes nada apuntado en los próximos $LIST_DAYS días."
                    else -> if (dayName != null) "You have nothing $dayName." else "You have nothing in the next $LIST_DAYS days."
                },
            )
        }
        val items = events.take(MAX_LISTED).map { event ->
            val start = event.start()
            val time = if (event.allDay) (if (spanish) "todo el día" else "all day") else SpokenMoment.time(start.hour, start.minute, spanish)
            if (date != null) "$time, ${event.title}" else "${SpokenMoment.day(start, now, spanish).trimEnd(',')} $time, ${event.title}"
        }
        val more = (events.size - MAX_LISTED).takeIf { it > 0 }?.let { if (spanish) " Y $it más." else " And $it more." }.orEmpty()
        val head = if (dayName != null) (if (spanish) "Tienes $dayName: " else "You have $dayName: ") else if (spanish) "Tienes " else "You have "
        return done(head + items.joinToString("; ") + "." + more)
    }

    private fun listAlarms(now: LocalDateTime, spanish: Boolean): String {
        val next = nextAlarm() ?: return if (spanish) "No hay ninguna alarma activa." else "No alarm is on."
        val mine = own.all().mapNotNull { refreshed(it, now) }.filter { it.kind == EntryKind.ALARM && it.at != next }
        val spoken = SpokenMoment.of(next, now, spanish)
        val others = if (mine.isEmpty()) "" else (if (spanish) " Además te he puesto: " else " I also set: ") + mine.joinToString("; ") { describe(it, now, spanish) } + "."
        return if (spanish) "La próxima alarma suena $spoken.$others El resto solo se ven en el Reloj." else "The next alarm rings $spoken.$others Any others only show in the Clock."
    }

    private fun showAlarms(spanish: Boolean): AgendaReply {
        launch(Intent(AlarmClock.ACTION_SHOW_ALARMS), leavesPanel = true)
        return failed(if (spanish) "Esa alarma se repite y solo se puede cambiar en el Reloj: te lo abro." else "That alarm repeats and can only be changed in the Clock: opening it.")
    }

    private fun dismiss(entry: OwnEntry): Boolean {
        val rang = nextAlarm()
        val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM)
            .putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_LABEL)
            .putExtra(AlarmClock.EXTRA_MESSAGE, entry.label)
        if (!launch(intent)) return false
        if (rang != entry.at) return true
        return poll(CLOCK_TIMEOUT_MS) { true.takeIf { nextAlarm() != entry.at } } == true
    }

    /** As the calendar has it now, or null once it is over or was removed elsewhere. */
    private fun refreshed(entry: OwnEntry, now: LocalDateTime): OwnEntry? {
        if (entry.eventId == null) {
            return if (entry.days.isNotEmpty()) entry.copy(at = When.Repeating(entry.days, entry.at.toLocalTime()).nextAfter(now)) else entry.takeIf { it.at.isAfter(now) }
        }
        val stored = calendars.read(entry.eventId) ?: return null
        val current = entry.copy(title = stored.title, at = stored.start())
        return current.takeIf { it.days.isNotEmpty() || it.at.isAfter(now) }
    }

    private fun nextAlarm(): LocalDateTime? = alarms.nextAlarmClock?.triggerTime?.let(::local)

    private fun launch(intent: Intent, leavesPanel: Boolean = false): Boolean =
        runCatching { launcher.launch(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), leavesPanel) }
            .onFailure { Log.w(TAG, "The clock could not be started", it) }
            .isSuccess

    private fun done(text: String) = AgendaReply(text, true)
    private fun failed(text: String) = AgendaReply(text, false)

    private fun ruleOf(days: Set<DayOfWeek>) =
        if (days.size == 7) "FREQ=DAILY" else "FREQ=WEEKLY;BYDAY=" + days.sorted().joinToString(",") { it.name.take(2) }

    private fun LocalDateTime.ceilToMinute() = truncatedTo(ChronoUnit.MINUTES).let { if (it == this) it else it.plusMinutes(1) }
    private fun LocalDateTime.millis() = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun StoredEvent.start() = local(startMillis)
    private fun local(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())

    private companion object {
        const val TAG = "Agenda"
        const val MAX_TIMER_SECONDS = 86_400
        const val REMINDER_MINUTES = 15
        const val EVENT_MINUTES = 60
        const val EVENT_ALERT_MINUTES = 10
        const val CLOCK_TIMEOUT_MS = 3_000L
        const val LIST_DAYS = 14L
        const val MAX_LISTED = 5
        const val STEM = 5
    }
}

/** The first moment after [now] that falls on one of the days. */
internal fun When.Repeating.nextAfter(now: LocalDateTime): LocalDateTime =
    (0L..7L).map { now.toLocalDate().plusDays(it).atTime(time) }.first { it.dayOfWeek in days && it.isAfter(now) }

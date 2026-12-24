package dev.localassistant.commands

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/**
 * Reads a reminder out of folded speech: "recuérdame el diecinueve de diciembre cancelar la
 * cuenta", "ponme un recordatorio mañana a las 5 de llamar a Ana", "remind me on Friday to pay".
 *
 * Left to the model, a reminder for a date became an alarm, which only knows a time of day, and
 * went off the next midnight. Dates are regular enough to read exactly.
 */
internal object Reminder {

    data class Parsed(
        val at: LocalDateTime,
        /** Which characters of the folded text are the reminder's subject, not its trigger or time. */
        val subject: BooleanArray,
        /** A reminder alerts at its time; an event or appointment a little before. */
        val isReminder: Boolean,
    )

    /**
     * The date [folded] names as a day of a month, in the year said or this one, without moving it
     * to next year: "qué día fue el 11 de noviembre" asks about a date that may have gone by.
     */
    fun exactDate(folded: String, today: LocalDate): LocalDate? {
        val match = DATES.first().regex.find(folded) ?: return null
        val day = number(match.groupValues[1]) ?: return null
        val month = MONTHS[match.groupValues[2]] ?: return null
        val year = match.groupValues[3].toIntOrNull() ?: today.year
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    /** True for a reminder request at all, with or without a day or time. */
    fun isRequest(folded: String) = TRIGGER.containsMatchIn(folded)

    /** The day [folded] names, for a request that is not a reminder (an alarm), or null. */
    fun dayIn(folded: String, now: LocalDateTime): LocalDate? {
        val today = now.toLocalDate()
        val text = folded.replace(PERIOD, " ")
        return DATES.firstNotNullOfOrNull { pattern -> pattern.regex.find(text)?.let { pattern.resolve(it, today) } }
    }

    /** Null when [folded] is not a reminder request, or names neither a day nor a time. */
    fun parse(folded: String, now: LocalDateTime): Parsed? {
        val text = folded.trimEnd('.', '!', '?', ' ')
        val trigger = TRIGGER.find(text) ?: return null
        val keep = BooleanArray(text.length) { it > trigger.range.last }

        fun cut(range: IntRange) = range.forEach { keep[it] = false }

        var time: Pair<Int, Int>? = null
        var timeText: String? = null
        TIME.find(text, trigger.range.last + 1)?.let { match ->
            timeText = match.value
            cut(match.range)
        }
        var defaultHour = DEFAULT_HOUR
        PERIOD.find(text, trigger.range.last + 1)?.let { match ->
            defaultHour = when (match.groupValues[1]) {
                "manana", "morning" -> DEFAULT_HOUR
                "tarde", "afternoon" -> AFTERNOON_HOUR
                else -> EVENING_HOUR
            }
            if (keep[match.range.first]) cut(match.range)
        }

        val today = now.toLocalDate()
        var date: LocalDate? = null
        for (pattern in DATES) {
            val match = pattern.regex.find(text, trigger.range.last + 1) ?: continue
            if (!keep[match.range.first]) continue
            date = pattern.resolve(match, today) ?: continue
            cut(match.range)
            break
        }

        timeText?.let { said ->
            // Read against eight in the morning of that day: "a las 5" is five in the afternoon,
            // "a las 9" nine in the morning, unless the words say otherwise.
            val reference = (date ?: today).atTime(DEFAULT_HOUR - 1, 0)
            time = ClockTime.parse(" " + SpokenText.digitize(said.replace(LEADING_ABOUT, "a ")) + " ", reference)
        }
        if (date == null && time == null) return null

        val clock = time?.let { (hour, minute) -> LocalTime.of(hour, minute) } ?: LocalTime.of(defaultHour, 0)
        var at = (date ?: today).atTime(clock)
        // A time alone means the next time the clock shows it.
        if (date == null && !at.isAfter(now)) at = at.plusDays(1)
        return Parsed(at, keep, isReminder = !EVENT_WORDS.containsMatchIn(trigger.value + " " + text.substring(trigger.range.last + 1).take(EVENT_LOOKAHEAD)))
    }

    /** The subject as the user said it, connectors trimmed, or null when nothing is left. */
    fun subject(original: String): String? = original
        .replace(Regex("\\s+"), " ")
        .trim()
        .replace(LEADING_CONNECTOR, "")
        .replace(TRAILING_CONNECTOR, "")
        .trim(' ', ',', '.', ':')
        .takeIf { it.isNotEmpty() }
        ?.replaceFirstChar { it.uppercase() }

    private class DatePattern(val regex: Regex, val resolve: (MatchResult, LocalDate) -> LocalDate?)

    private val EVENT_WORDS = Regex("""\b(?:evento|event|cita|reunion|meeting|appointment)\b""")
    private const val EVENT_LOOKAHEAD = 12
    private const val DEFAULT_HOUR = 9
    private const val AFTERNOON_HOUR = 17
    private const val EVENING_HOUR = 21

    private val TRIGGER = Regex(
        """^(?:(?:ponme|pon|ponemos|ponnos|pongamos|crea(?:me)?|creame|anade(?:me)?|hazme|programa(?:me)?|apunta(?:me)?|agenda(?:me)?|quiero) (?:un |una )?""" +
            """(?:(?:recordatorio|aviso|evento)(?: para| de| que)?|(?=(?:cita|reunion)\b))|""" +
            """(?:(?:ponme|pon|crea(?:me)?|anade(?:me)?|apunta(?:me)?) )?(?:en el calendario|en la agenda)(?: que)?|""" +
            """recuerdame(?: que)?|""" +
            """avisame(?= (?:el|manana|pasado|hoy|este|esta|la proxima|el proximo|dentro)\b)|""" +
            """remind me(?: to)?|(?:set|create|add|make) (?:me )?an? (?:reminder|event)(?: to| for)?)\b""",
    )

    private const val NUMBER =
        """(?:\d{1,2}|uno|una|un|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce|trece|catorce|quince|""" +
            """dieciseis|diecisiete|dieciocho|diecinueve|veinte|veintiuno|veintiuna|veintiun|veintidos|veintitres|""" +
            """veinticuatro|veinticinco|veintiseis|veintisiete|veintiocho|veintinueve|treinta(?: y (?:uno|una))?|""" +
            """one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"""

    private val TIME = Regex(
        """\b(?:a|para|sobre|hacia) (?:la|las) $NUMBER(?:(?::|\.|h| )\d{2})?""" +
            """(?: (?:y|menos) (?:media|cuarto|$NUMBER))?(?: (?:de la (?:manana|tarde|noche|madrugada)|del mediodia|en punto))?\b|""" +
            """\bat \d{1,2}(?::\d{2})?(?: ?(?:am|pm|a\.m\.|p\.m\.))?(?: (?:in the (?:morning|afternoon|evening)|at night|tonight))?\b|""" +
            """\b(?:al|a) mediodia\b""",
    )
    private val PERIOD = Regex("""\b(?:por la|en la|in the|de la) (manana|tarde|noche|morning|afternoon|evening)\b""")
    private val LEADING_ABOUT = Regex("""^(?:sobre|hacia|para)\b""")

    private val MONTHS = mapOf(
        "enero" to 1, "febrero" to 2, "marzo" to 3, "abril" to 4, "mayo" to 5, "junio" to 6, "julio" to 7,
        "agosto" to 8, "septiembre" to 9, "setiembre" to 9, "octubre" to 10, "noviembre" to 11, "diciembre" to 12,
        "january" to 1, "february" to 2, "march" to 3, "april" to 4, "may" to 5, "june" to 6, "july" to 7,
        "august" to 8, "september" to 9, "october" to 10, "november" to 11, "december" to 12,
    )
    private val MONTH = MONTHS.keys.joinToString("|", "(", ")")

    private val WEEKDAYS = mapOf(
        "lunes" to DayOfWeek.MONDAY, "martes" to DayOfWeek.TUESDAY, "miercoles" to DayOfWeek.WEDNESDAY,
        "jueves" to DayOfWeek.THURSDAY, "viernes" to DayOfWeek.FRIDAY, "sabado" to DayOfWeek.SATURDAY,
        "domingo" to DayOfWeek.SUNDAY, "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY, "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY,
        "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY,
    )
    private val WEEKDAY = WEEKDAYS.keys.joinToString("|", "(", ")")

    private fun number(words: String): Int? =
        Regex("\\d+").find(SpokenText.digitize(words.replace("primero", "1")))?.value?.toInt()

    /** That day of that month, next year when it has already gone by this year. */
    private fun dayOf(day: Int?, month: Int?, year: Int?, today: LocalDate): LocalDate? {
        day ?: return null
        val wanted = runCatching {
            when {
                year != null && month != null -> LocalDate.of(year, month, day)
                month != null -> LocalDate.of(today.year, month, day).let { if (it < today) it.plusYears(1) else it }
                else -> LocalDate.of(today.year, today.monthValue, day).let { if (it < today) it.plusMonths(1) else it }
            }
        }.getOrNull()
        return wanted
    }

    private val DATES = listOf(
        // "el 19 de diciembre", "el diecinueve de diciembre de 2027", "19 de diciembre"
        DatePattern(Regex("""\b(?:el (?:dia )?|dia )?($NUMBER|primero) de $MONTH(?: de(?:l)? (\d{4}))?\b""")) { m, today ->
            dayOf(number(m.groupValues[1]), MONTHS[m.groupValues[2]], m.groupValues[3].toIntOrNull(), today)
        },
        // "on December 19", "December 19th"
        DatePattern(Regex("""\b(?:on )?$MONTH (\d{1,2})(?:st|nd|rd|th)?(?:,? (\d{4}))?\b""")) { m, today ->
            dayOf(m.groupValues[2].toInt(), MONTHS[m.groupValues[1]], m.groupValues[3].toIntOrNull(), today)
        },
        // "on the 19th of December"
        DatePattern(Regex("""\b(?:on )?(?:the )?(\d{1,2})(?:st|nd|rd|th)? of $MONTH\b""")) { m, today ->
            dayOf(m.groupValues[1].toInt(), MONTHS[m.groupValues[2]], null, today)
        },
        // "el 19/12", "19/12/2027"
        DatePattern(Regex("""\b(?:el )?(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?\b""")) { m, today ->
            val year = m.groupValues[3].toIntOrNull()?.let { if (it < 100) it + 2000 else it }
            dayOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), year, today)
        },
        DatePattern(Regex("""\bpasado manana\b""")) { _, today -> today.plusDays(2) },
        DatePattern(Regex("""\b(?:manana|tomorrow)\b""")) { _, today -> today.plusDays(1) },
        DatePattern(Regex("""\b(?:hoy|today|esta tarde|esta noche|tonight)\b""")) { _, today -> today },
        // "el viernes", "el próximo lunes", "next Friday": the next one, never today.
        DatePattern(Regex("""\b(?:el (?:proximo )?|este |esta |la proxima |on |next |this )?$WEEKDAY(?: que viene| proximo)?\b""")) { m, today ->
            WEEKDAYS[m.groupValues[1]]?.let { today.with(TemporalAdjusters.next(it)) }
        },
        // "el 19", "el día 3": this month, or next month once it has gone by.
        DatePattern(Regex("""\b(?:el dia|el|dia) ($NUMBER|primero)\b(?! (?:de la|del|y|menos|minutos|horas))""")) { m, today ->
            dayOf(number(m.groupValues[1]), null, null, today)
        },
    )

    // Speech adds fillers ("eh, de dentista") that are not part of the subject.
    private val LEADING_CONNECTOR =
        Regex("""^(?:(?:de|que|para|a|el|la|to|about|for|eh|em|ehm|pues|bueno|vale|um|uh|,)[,.]?\s+)+""", RegexOption.IGNORE_CASE)
    private val TRAILING_CONNECTOR = Regex("""(?:\s+(?:de|para|a|el|la|y|to|on|at|,))+$""", RegexOption.IGNORE_CASE)
}

package dev.localassistant.commands

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/** When something should happen, as far as the words say. */
sealed interface When {
    /** Always later than the moment it was said. */
    data class At(val moment: LocalDateTime) : When

    data class In(val seconds: Int) : When

    data class Repeating(val days: Set<DayOfWeek>, val time: LocalTime) : When

    /** A moment that has already gone by. */
    data object Past : When

    /** A time was said but it is incomplete, impossible or of a kind not supported; ask, never guess. */
    data class Unclear(val why: Why) : When

    enum class Why { NEEDS_TIME, NEEDS_DAY, IMPOSSIBLE, REPETITION }
}

/**
 * Reads when something should happen out of folded Spanish or English speech. The language model
 * never does this: asked to, it put "mañana" on today and read a five as a three.
 */
internal object WhenParser {

    enum class Style {
        /** Something to be reminded of: hours without "de la mañana" are waking hours. */
        REMINDER,

        /** An alarm rings the next time the clock shows its hour, and needs an hour. */
        ALARM,
    }

    /** [rest] marks the characters that are not part of the time. */
    class Parsed(val moment: When?, val rest: BooleanArray)

    /**
     * [wholeIsTime] is for text known to hold nothing but a time, where "las 7" or "20 minutos"
     * need no preposition and "del viernes" is the time rather than part of a name.
     */
    fun parse(folded: String, now: LocalDateTime, style: Style, wholeIsTime: Boolean = false): Parsed {
        val reading = Reading(folded, wholeIsTime)
        val moment = resolve(reading, now, style)
        return Parsed(moment, reading.rest)
    }

    /**
     * The date [folded] names as a day of a month, in the year said or this one, without moving it
     * to next year: "qué día fue el 11 de noviembre" asks about a date that may have gone by.
     */
    fun exactDate(folded: String, today: LocalDate): LocalDate? {
        val match = DAY_OF_MONTH.find(folded) ?: return null
        val day = number(match.groupValues[1]) ?: return null
        val month = MONTHS[match.groupValues[2]] ?: return null
        val year = match.groupValues[3].toIntOrNull() ?: today.year
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    /** The day and the hours of day some words point at, to find an entry by them. */
    class Hint(val date: LocalDate?, val hours: List<Int>?, val minute: Int, val rest: BooleanArray)

    /** Reads "de las 7", "del viernes" or "de mañana a las 5" as a description of something already set. */
    fun hint(folded: String, now: LocalDateTime): Hint {
        val reading = Reading(folded, wholeIsTime = true)
        val clock = clock(reading)?.let { Clock(it.hour, it.minute, it.period ?: reading.take(PART_OF_DAY)?.let { part -> periodOf(part.value) }) }
        val date = (date(reading, now.toLocalDate()) as? Day.On)?.date
        val hours = clock?.let { said -> fixedHour(said)?.let(::listOf) ?: listOf(said.hour % 12, said.hour % 12 + 12) }
        return Hint(date, hours?.map { it % 24 }, clock?.minute ?: 0, reading.rest)
    }

    /** True for text that says when and nothing else, such as "mañana a las cinco" or "las 8". */
    fun isWhollyTime(folded: String): Boolean {
        val parsed = parse(folded, LocalDateTime.now(), Style.REMINDER, wholeIsTime = true)
        return parsed.moment != null && folded.indices.none { parsed.rest[it] && folded[it].isLetterOrDigit() }
    }

    /**
     * Where something at [from] goes when moved to [folded]: "al viernes" keeps its hour, "a las
     * cinco" keeps its day.
     */
    fun moved(folded: String, from: LocalDateTime, now: LocalDateTime, style: Style): When? {
        val hint = hint(folded, now)
        val whole = parse(folded, now, style, wholeIsTime = true).moment
        if (whole !is When.At) return whole
        val at = when {
            hint.hours == null -> (hint.date ?: return whole).atTime(from.toLocalTime())
            hint.date == null && from.toLocalDate() > now.toLocalDate() ->
                from.toLocalDate().atTime(hint.hours.singleOrNull() ?: hourOn(Clock(hint.hours.first().let { if (it == 0) 12 else it }, 0, null), style), hint.minute)
            else -> whole.moment
        }
        return if (at.isAfter(now)) When.At(at) else When.Past
    }

    /** Takes pieces out of the text as they are understood, so none is read twice. */
    private class Reading(val text: String, val wholeIsTime: Boolean) {
        val rest = BooleanArray(text.length) { true }

        fun take(regex: Regex): MatchResult? {
            val match = regex.findAll(text).firstOrNull { found -> found.range.all { rest[it] } } ?: return null
            match.range.forEach { rest[it] = false }
            return match
        }

        /** As [take], for a day that may belong to a name: "la cita del viernes" says which one, not when. */
        fun takeDay(regex: Regex): MatchResult? {
            val match = regex.findAll(text).firstOrNull { found ->
                found.range.all { rest[it] } && (wholeIsTime || !NAMES_SOMETHING.containsMatchIn(text.substring(0, found.range.first)))
            } ?: return null
            match.range.forEach { rest[it] = false }
            return match
        }

        /** Takes [regex] only when it starts right after [end]. */
        fun takeAt(regex: Regex, end: Int): MatchResult? {
            val match = regex.matchAt(text, end + 1) ?: return null
            match.range.forEach { rest[it] = false }
            return match
        }
    }

    private enum class Period { DAWN, MORNING, NOON, AFTERNOON, NIGHT }

    private class Clock(val hour: Int, val minute: Int, val period: Period?)

    private fun resolve(r: Reading, now: LocalDateTime, style: Style): When? {
        val today = now.toLocalDate()
        val days = repeatedDays(r)
        if (days == null && r.take(OTHER_REPETITION) != null) return When.Unclear(When.Why.REPETITION)

        if (days == null) {
            val length = r.take(IN_LENGTH) ?: if (r.wholeIsTime) r.take(BARE_LENGTH) else null
            length?.let { SpokenText.seconds(SpokenText.digitize(it.groupValues[1])) }?.let { return When.In(it) }
        }

        val clockSaid = clock(r)
        val thisPart = r.take(THIS_PART)?.let { periodOf(it.value) }
        val part = thisPart ?: r.take(PART_OF_DAY)?.let { periodOf(it.value) }
        val clock = clockSaid?.let { Clock(it.hour, it.minute, it.period ?: part) }
        if (clock != null && (clock.hour > 24 || clock.minute > 59)) return When.Unclear(When.Why.IMPOSSIBLE)

        if (days != null) {
            val time = when {
                clock != null -> LocalTime.of(hourOn(clock, style) % 24, clock.minute)
                style == Style.ALARM -> return When.Unclear(When.Why.NEEDS_TIME)
                else -> LocalTime.of(defaultHour(part), 0)
            }
            return When.Repeating(days, time)
        }

        val date = when (val said = date(r, today)) {
            is Day.On -> said.date
            Day.Impossible -> return When.Unclear(When.Why.IMPOSSIBLE)
            Day.Vague -> return When.Unclear(When.Why.NEEDS_DAY)
            null -> if (thisPart != null) today else null
        }
        if (date != null && date < today) return When.Past
        return when {
            clock != null -> atClock(clock, date, now, style)
            date == null && part == null -> null
            style == Style.ALARM -> When.Unclear(When.Why.NEEDS_TIME)
            else -> atDefault(part, date, now)
        }
    }

    private fun atDefault(part: Period?, date: LocalDate?, now: LocalDateTime): When {
        val at = (date ?: now.toLocalDate()).atTime(defaultHour(part), 0)
        return when {
            at.isAfter(now) -> When.At(at)
            date == null -> When.At(at.plusDays(1))
            part != null -> When.Past
            else -> When.Unclear(When.Why.NEEDS_TIME)
        }
    }

    private fun atClock(clock: Clock, date: LocalDate?, now: LocalDateTime, style: Style): When {
        val today = now.toLocalDate()
        fun at(day: LocalDate, hour: Int) = day.plusDays((hour / 24).toLong()).atTime(hour % 24, clock.minute)
        if (date != null && date > today) return When.At(at(date, hourOn(clock, style)))

        val hours = fixedHour(clock)?.let(::listOf) ?: listOf(clock.hour % 12, clock.hour % 12 + 12, 24).filter { it < 24 || clock.hour == 12 }
        if (date != null) {
            return hours.map { at(today, it) }.firstOrNull { it.isAfter(now) }?.let(When::At) ?: When.Past
        }
        // Nobody asks at noon to be reminded at three without meaning the afternoon.
        val waking = hours.filter { fixedHour(clock) != null || style == Style.ALARM || it % 24 >= FIRST_WAKING_HOUR }
        return When.At(
            waking.flatMap { hour -> listOf(at(today.minusDays(1), hour), at(today, hour), at(today.plusDays(1), hour)) }
                .filter { it.isAfter(now) }
                .min(),
        )
    }

    /** The hour of the day, 24 and over for the small hours that end that day; null when it could be either half. */
    private fun fixedHour(clock: Clock): Int? {
        val hour = clock.hour
        if (hour > 12 || hour == 0) return hour
        return when (clock.period) {
            Period.DAWN -> hour % 12
            Period.MORNING -> hour
            Period.NOON, Period.AFTERNOON -> hour % 12 + 12
            Period.NIGHT -> if (hour == 12 || hour < FIRST_NIGHT_HOUR) hour % 12 + 24 else hour + 12
            null -> null
        }
    }

    /** The hour meant on a day that is not today, where the current time says nothing. */
    private fun hourOn(clock: Clock, style: Style): Int = fixedHour(clock) ?: when {
        clock.hour == 12 || style == Style.ALARM || clock.hour >= FIRST_WAKING_HOUR -> clock.hour
        else -> clock.hour + 12
    }

    private fun defaultHour(part: Period?) = when (part) {
        null, Period.MORNING -> 9
        Period.DAWN -> 6
        Period.NOON -> 12
        Period.AFTERNOON -> 17
        Period.NIGHT -> 21
    }

    private fun periodOf(words: String): Period = when {
        "madrugada" in words -> Period.DAWN
        "mediodia" in words -> Period.NOON
        "tarde" in words || "afternoon" in words || "pm" in words || "p.m" in words -> Period.AFTERNOON
        "evening" in words || "noche" in words || "night" in words -> Period.NIGHT
        else -> Period.MORNING
    }

    private fun clock(r: Reading): Clock? {
        if (r.take(MIDDAY) != null) return Clock(12, 0, Period.NOON)
        if (r.take(MIDNIGHT) != null) return Clock(12, 0, Period.NIGHT)
        r.take(PAST_TO)?.let { match ->
            val hour = number(match.groupValues[2]) ?: return null
            val period = r.takeAt(PERIOD_AFTER, match.range.last)?.let { periodOf(it.value) }
            return when (match.groupValues[1]) {
                "half past" -> Clock(hour, 30, period)
                "quarter past" -> Clock(hour, 15, period)
                else -> Clock(hourBefore(hour), 45, period)
            }
        }
        val match = r.take(AT_HOUR) ?: r.take(DIGITAL) ?: if (r.wholeIsTime) r.take(BARE_HOUR) else null
        match ?: return null
        val hour = number(match.groupValues[1]) ?: return null
        val minutes = match.groupValues[2].ifEmpty { null }?.toInt()
        var end = match.range.last
        var clock = hour to (minutes ?: 0)
        if (minutes == null) {
            r.takeAt(MINUTES_AFTER, end)?.let { extra ->
                end = extra.range.last
                val amount = when (val said = extra.groupValues[2].ifEmpty { extra.groupValues[3] }) {
                    "media" -> 30
                    "cuarto" -> 15
                    else -> number(said) ?: 0
                }
                clock = if (extra.groupValues[1] == "menos") hourBefore(hour) to 60 - amount else hour to amount
            }
        }
        val period = r.takeAt(PERIOD_AFTER, end)?.let { found ->
            if (AM.containsMatchIn(found.value)) {
                if (clock.first == 12) Period.DAWN else Period.MORNING
            } else {
                periodOf(found.value)
            }
        }
        r.takeAt(SHARP, r.rest.indexOfLast { !it })
        return Clock(clock.first, clock.second, period)
    }

    private fun hourBefore(hour: Int) = if (hour == 1) 12 else hour - 1

    private fun repeatedDays(r: Reading): Set<DayOfWeek>? = when {
        r.take(EVERY_DAY) != null -> DayOfWeek.entries.toSet()
        r.take(WORKDAYS) != null -> DayOfWeek.entries.filter { it < DayOfWeek.SATURDAY }.toSet()
        r.take(WEEKENDS) != null -> setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        else -> r.take(EVERY_NAMED_DAY)?.let { match ->
            Regex(WEEKDAY).findAll(match.value).mapNotNull { WEEKDAYS[it.value] }.toSet()
        }
    }

    private sealed interface Day {
        data class On(val date: LocalDate) : Day
        data object Impossible : Day

        /** "El mes que viene": some day, but not which. */
        data object Vague : Day
    }

    private fun date(r: Reading, today: LocalDate): Day? {
        r.take(DAYS_AHEAD)?.let { match ->
            val count = (number(match.groupValues[1]) ?: 1).toLong()
            return Day.On(
                when (match.groupValues[2].first()) {
                    'd' -> today.plusDays(count)
                    's', 'w' -> today.plusWeeks(count)
                    else -> today.plusMonths(count)
                },
            )
        }
        r.takeDay(DAY_OF_MONTH)?.let { m -> return dayOf(m.groupValues[1], MONTHS[m.groupValues[2]], m.groupValues[3], today) }
        r.takeDay(MONTH_DAY)?.let { m -> return dayOf(m.groupValues[2], MONTHS[m.groupValues[1]], m.groupValues[3], today) }
        r.takeDay(SLASHED)?.let { m -> return dayOf(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3], today) }
        if (r.takeDay(AFTER_TOMORROW) != null) return Day.On(today.plusDays(2))
        if (r.takeDay(TOMORROW) != null) return Day.On(today.plusDays(1))
        if (r.takeDay(TODAY) != null) return Day.On(today)
        val nextWeek = r.takeDay(NEXT_WEEK) != null
        r.takeDay(NAMED_DAY)?.let { match ->
            val day = WEEKDAYS.getValue(match.groupValues[1])
            val from = if (nextWeek) today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).minusDays(1) else today
            return Day.On(from.with(TemporalAdjusters.next(day)))
        }
        if (nextWeek) return Day.On(today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)))
        if (r.takeDay(WEEKEND) != null) return Day.On(today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)))
        if (r.takeDay(NEXT_MONTH) != null) return Day.Vague
        return r.takeDay(DAY_ONLY)?.let { m -> dayOf(m.groupValues[1], null, "", today) }
    }

    /** That day of that month; the next one to come when the year or the month was not said. */
    private fun dayOf(dayWords: String, month: Int?, year: String, today: LocalDate): Day {
        val day = number(dayWords) ?: return Day.Impossible
        if (day !in 1..31 || (month != null && month !in 1..12)) return Day.Impossible
        year.toIntOrNull()?.let { said ->
            val full = if (said < 100) said + 2000 else said
            return runCatching { LocalDate.of(full, month!!, day) }.getOrNull()?.let(Day::On) ?: Day.Impossible
        }
        val candidates = if (month != null) {
            // Up to eight years, so that 29 February finds its leap year.
            (0..8).asSequence().mapNotNull { runCatching { LocalDate.of(today.year + it, month, day) }.getOrNull() }
        } else {
            (0L..12L).asSequence().mapNotNull { ahead ->
                today.withDayOfMonth(1).plusMonths(ahead).takeIf { day <= it.lengthOfMonth() }?.withDayOfMonth(day)
            }
        }
        return candidates.firstOrNull { it >= today }?.let(Day::On) ?: Day.Impossible
    }

    private fun number(words: String): Int? = when (words) {
        "un", "una", "uno", "a", "an", "primero" -> 1
        else -> Regex("\\d+").find(SpokenText.digitize(words))?.value?.toIntOrNull()
    }

    private const val UNITS = "uno|una|un|dos|tres|cuatro|cinco|seis|siete|ocho|nueve"
    private const val UNITS_EN = "one|two|three|four|five|six|seven|eight|nine"
    private const val NUMBER =
        """(?:\d{1,3}|(?:treinta|cuarenta|cincuenta|sesenta|setenta|ochenta|noventa)(?: y (?:$UNITS))?|""" +
            """veintiuno|veintiuna|veintiun|veintidos|veintitres|veinticuatro|veinticinco|veintiseis|veintisiete|veintiocho|""" +
            """veintinueve|veinte|diez|once|doce|trece|catorce|quince|dieciseis|diecisiete|dieciocho|diecinueve|$UNITS|""" +
            """(?:twenty|thirty|forty|fifty)(?:[ -](?:$UNITS_EN))?|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|""" +
            """seventeen|eighteen|nineteen|$UNITS_EN)"""

    private const val LENGTH_UNIT = "(?:horas?|hours?|h|minutos?|minutes?|mins?|segundos?|seconds?|segs?|secs?)"
    private const val LENGTH =
        """((?:(?:un |tres )?cuartos? de hora|media hora|medio minuto|(?:a )?quarter of an hour|half an hour|""" +
            """(?:$NUMBER|an?) ?$LENGTH_UNIT\b(?:(?: y | and |, | )(?:media\b|cuarto\b|a half\b|$NUMBER $LENGTH_UNIT\b))*))\b"""
    private val IN_LENGTH = Regex("""\b(?:para )?(?:en|dentro de|de aqui a|cuando (?:pasen?|hayan pasado)|in|within) $LENGTH""")
    private val BARE_LENGTH = Regex("""^\s*$LENGTH""")
    private val DAYS_AHEAD = Regex("""\b(?:para )?(?:en|dentro de|de aqui a|in) ($NUMBER|an?) (dias?|semanas?|mes(?:es)?|days?|weeks?|months?)\b""")

    // "A las cinco treinta" has its minutes; "a las cinco dos barras de pan" does not.
    private val AT_HOUR = Regex(
        """\b(?:(?:para |sobre |hacia |desde |a eso de )?(?:a )?las? |at |by )($NUMBER)\b(?:(?:[:.h]| )(\d{2})\b)?""",
    )
    private val DIGITAL = Regex("""(?:\bfor )?\b(\d{1,2})(?:[:.](\d{2})\b|(?= ?[ap]\.?m\b))""")
    private val BARE_HOUR = Regex("""^\s*(?:for )?($NUMBER)\b(?:(?:[:.h]| )(\d{2})\b)?""")
    private val PAST_TO = Regex("""\b(?:at |for )?(half past|quarter past|quarter to) ($NUMBER)\b""")
    private val MINUTES_AFTER = Regex(""" (y|menos) (media|cuarto|$NUMBER)\b| (quince|treinta|cuarenta y cinco|thirty|fifteen|forty[ -]five)\b""")
    private val PERIOD_AFTER = Regex(
        """,? ?(?:(?:de|por|en) la (?:manana|tarde|noche|madrugada)|del mediodia|[ap]\.?m\b\.?|in the (?:morning|afternoon|evening)|at night|tonight)""",
    )
    private val AM = Regex("""a\.?m""")
    private val SHARP = Regex(""" (?:en punto|o'clock|sharp)\b""")
    private val MIDDAY = Regex("""\b(?:a|al|at) (?:mediodia|noon|midday)\b""")
    private val MIDNIGHT = Regex("""\b(?:a|at) (?:la )?(?:medianoche|media noche|midnight)\b""")
    private val THIS_PART = Regex("""\b(?:esta (?:manana|tarde|noche|madrugada)|this (?:morning|afternoon|evening)|tonight)\b""")
    private val PART_OF_DAY = Regex("""\b(?:(?:por|en) la (?:manana|tarde|noche|madrugada)|in the (?:morning|afternoon|evening)|at night)\b""")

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

    private val EVERY_DAY = Regex("""\b(?:todos los dias|cada dia|a diario|diariamente|every ?day|daily)\b""")
    private val WORKDAYS = Regex("""\b(?:de lunes a viernes|entre semana|(?:todos )?los dias laborables|(?:on |every )?weekdays?|(?:from )?monday to friday)\b""")
    private val WEEKENDS = Regex("""\b(?:(?:todos )?los fines de semana|cada fin de semana|every weekend|(?:on|at) weekends)\b""")
    private val EVERY_NAMED_DAY = Regex(
        """\b(?:cada|todos los|los|every|on(?= \w+days\b)) ${WEEKDAY}s?(?:(?:, | y | and )(?:los |cada |every )?${WEEKDAY}s?)*\b""",
    )
    private val OTHER_REPETITION = Regex(
        """\b(?:cada|every) (?:$NUMBER )?(?:horas?|minutos?|dias|semanas?|mes|meses|anos?|hours?|minutes?|days|weeks?|months?|years?)\b|""" +
            """\b(?:todos los (?:meses|anos)|todas las semanas|mensualmente|monthly|weekly|yearly)\b""",
    )

    private val DAY_OF_MONTH = Regex(
        """\b(?:para )?(?:on )?(?:el |the )?(?:dia )?(?:(?:lunes|martes|miercoles|jueves|viernes|sabado|domingo),? )?""" +
            """($NUMBER|primero)(?:st|nd|rd|th)? (?:de|of) $MONTH(?: del? (\d{4}))?\b""",
    )
    private val MONTH_DAY = Regex("""\b(?:on )?$MONTH (\d{1,2})(?:st|nd|rd|th)?\b(?:,? (\d{4}))?""")
    private val SLASHED = Regex("""\b(?:para )?(?:el )?(\d{1,2})/(\d{1,2})(?:/(\d{4}|\d{2}))?\b""")
    private val AFTER_TOMORROW = Regex("""\b(?:para )?(?:pasado manana|the day after tomorrow)\b""")
    private val TOMORROW = Regex("""\b(?:para )?(?:manana|tomorrow)\b""")
    private val TODAY = Regex("""\b(?:para )?(?:hoy|today)\b""")
    private val NEXT_WEEK = Regex("""\b(?:para |de )?(?:la semana que viene|la proxima semana|la semana proxima|next week)\b""")
    private val NEXT_MONTH = Regex("""\b(?:el mes que viene|el proximo mes|next month|algun dia|someday)\b""")
    private val WEEKEND = Regex("""\b(?:para )?(?:(?:este|el) (?:proximo )?(?:fin de semana|finde)|this weekend)\b""")
    private val NAMED_DAY = Regex(
        """\b(?:para )?(?:el (?:proximo )?|este (?:proximo )?|on |next |this )?$WEEKDAY(?: que viene| proximo)?\b(?: (?:dia )?\d{1,2}\b(?! (?:de|a|:)))?""",
    )
    private val DAY_ONLY = Regex("""\b(?:para )?(?:el dia|el|dia) ($NUMBER|primero)\b(?! (?:de la|del|y|menos|minutos|horas))""")

    /** "La cita del", "el recordatorio de": the day that follows says which one it is. */
    private val NAMES_SOMETHING = Regex("""(?<!antes )(?<!despues )(?<!partir )\b(?:del|de|de la|de los|de este|of|from)\s$""")

    private const val FIRST_WAKING_HOUR = 7
    private const val FIRST_NIGHT_HOUR = 6
}

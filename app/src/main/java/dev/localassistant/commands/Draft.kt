package dev.localassistant.commands

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * An alarm, timer, reminder or event being put together. It is only acted on once nothing is
 * missing: an incomplete one is asked about, and the next thing the user says fills the gap.
 */
data class Draft(
    val kind: EntryKind,
    val title: String?,
    val moment: When?,
    /** The folded words the moment was read from, so an hour said later can join a day said now. */
    val timeWords: String = "",
) {
    enum class Gap { TITLE, DAY, TIME, PAST, IMPOSSIBLE, REPETITION }

    val gap: Gap?
        get() = when (moment) {
            null -> if (kind == EntryKind.ALARM || kind == EntryKind.TIMER) Gap.TIME else Gap.DAY
            When.Past -> Gap.PAST
            is When.Unclear -> when (moment.why) {
                When.Why.NEEDS_TIME -> Gap.TIME
                When.Why.NEEDS_DAY -> Gap.DAY
                When.Why.IMPOSSIBLE -> Gap.IMPOSSIBLE
                When.Why.REPETITION -> Gap.REPETITION
            }
            else -> if (title == null && (kind == EntryKind.REMINDER || kind == EntryKind.EVENT)) Gap.TITLE else null
        }

    /** This draft with [reply] filling its gap, or null when the reply is about something else. */
    fun answeredWith(reply: String, now: LocalDateTime): Draft? {
        val said = Said.of(reply) ?: return null
        if (gap == Gap.TITLE) {
            return copy(title = Titles.clean(said.text)?.takeIf { it.split(' ').size <= MAX_TITLE_WORDS } ?: return null)
        }
        val style = if (kind == EntryKind.ALARM) WhenParser.Style.ALARM else WhenParser.Style.REMINDER
        val alone = WhenParser.parse(said.folded, now, style, wholeIsTime = true)
        alone.moment ?: return null
        // Anything beyond the time itself has to be a word or two, or it is a new sentence.
        if (Titles.words(said.kept(alone.rest)).size > MAX_EXTRA_WORDS) return null
        val words = if (gap == Gap.TIME) "$timeWords ${said.folded}".trim() else said.folded
        val joined = WhenParser.parse(words, now, style, wholeIsTime = true).moment
        return copy(moment = joined ?: alone.moment, timeWords = words)
    }

    private companion object {
        const val MAX_TITLE_WORDS = 20
        const val MAX_EXTRA_WORDS = 2
    }
}

/** What an entry is about, once the words that ask for it and say when are gone. */
internal object Titles {
    fun clean(original: String): String? = original
        .replace(Regex("\\s+"), " ")
        .replace(Regex(" ([,.])"), "$1")
        .trim()
        .replace(LEADING_CONNECTOR, "")
        .replace(TRAILING_CONNECTOR, "")
        .trim(' ', ',', '.', ':', '?', '!')
        .takeIf { it.isNotEmpty() }
        ?.replaceFirstChar { it.uppercase() }

    /** The words that tell one entry from another, folded. */
    fun words(text: String): List<String> =
        SpokenText.fold(text).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in FILLER }

    // Speech adds fillers ("eh, de comprar pan") that are not part of the subject.
    private val LEADING_CONNECTOR =
        Regex("""^[\s,.:]*(?:(?:de|que|para|a|al|el|la|lo de|to|about|for|eh|em|ehm|pues|bueno|vale|um|uh)[,.]?\s+)+|^[\s,.:]+""", RegexOption.IGNORE_CASE)
    private val TRAILING_CONNECTOR =
        Regex("""(?:[\s,]+(?:de|del|para|a|al|el|la|y|to|on|at|for))+[\s,.]*$""", RegexOption.IGNORE_CASE)
    private val FILLER = setOf(
        "de", "del", "la", "el", "lo", "los", "las", "a", "al", "que", "para", "con", "en", "y", "mi", "un", "una",
        "por", "the", "of", "to", "for", "my", "with", "and", "eh", "ese", "esa", "este", "esta", "puesto", "puesta",
    )
}

/** Days and hours as a person would say them. */
internal object SpokenMoment {
    fun day(at: LocalDateTime, now: LocalDateTime, spanish: Boolean): String {
        val date = at.toLocalDate()
        val today = now.toLocalDate()
        val full = date.format(DateTimeFormatter.ofPattern(if (spanish) "EEEE d 'de' MMMM" else "EEEE, MMMM d", locale(spanish)))
        val year = if (date.year != today.year && date > today.plusMonths(6)) (if (spanish) " de ${date.year}" else ", ${date.year}") else ""
        return when (date) {
            today -> if (spanish) "hoy" else "today"
            today.plusDays(1) -> if (spanish) "mañana, $full," else "tomorrow, $full,"
            else -> if (spanish) "el $full$year" else "on $full$year"
        }
    }

    fun time(hour: Int, minute: Int, spanish: Boolean): String {
        val clock = "%d:%02d".format(hour, minute)
        return if (!spanish) "at $clock" else if (hour == 1) "a la $clock" else "a las $clock"
    }

    fun of(at: LocalDateTime, now: LocalDateTime, spanish: Boolean) = "${day(at, now, spanish)} ${time(at.hour, at.minute, spanish)}"

    fun of(repeating: When.Repeating, spanish: Boolean): String {
        val days = repeating.days.sorted()
        val workdays = days.size == 5 && days.last().value == 5
        val names = days.map { it.getDisplayName(java.time.format.TextStyle.FULL, locale(spanish)) }
        val said = when {
            days.size == 7 -> if (spanish) "todos los días" else "every day"
            workdays -> if (spanish) "de lunes a viernes" else "Monday to Friday"
            spanish -> "los " + listed(names.map { if (it.endsWith("s")) it else it + "s" }, true)
            else -> "every " + listed(names, false)
        }
        return "$said ${time(repeating.time.hour, repeating.time.minute, spanish)}"
    }

    fun listed(items: List<String>, spanish: Boolean): String =
        if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString(", ") + (if (spanish) " y " else " and ") + items.last()

    private fun locale(spanish: Boolean) = if (spanish) Locale.forLanguageTag("es-ES") else Locale.ENGLISH
}

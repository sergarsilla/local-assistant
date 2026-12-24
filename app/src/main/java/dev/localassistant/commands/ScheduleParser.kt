package dev.localassistant.commands

import java.time.LocalDateTime

/**
 * Orders about alarms, timers, reminders and events. An order starts with its verb, or with the
 * time and then the verb; a sentence that merely mentions an alarm ("el otro día puse una
 * alarma") does not, and is never taken for one.
 */
internal object ScheduleParser {

    fun parse(said: Said, now: LocalDateTime): Command? =
        oneAtATime(said, now) ?: single(said, now)

    private fun single(said: Said, now: LocalDateTime): Command? =
        noted(said, now) ?: delete(said) ?: move(said) ?: list(said) ?: timer(said) ?: create(said, now)

    private fun oneAtATime(said: Said, now: LocalDateTime): Command? {
        val joint = SECOND_ORDER.find(said.folded) ?: return null
        val first = Said.of(said.original(0 until joint.range.first))?.let { single(it, now) } ?: return null
        return Command.OneAtATime(first, said.original(joint.groups[1]!!.range))
    }

    private fun delete(said: Said): Command? {
        if (DELETE_LAST.matches(said.folded)) return Command.Delete(Target(null, "", last = true))
        val match = DELETE.find(said.folded) ?: return null
        return Command.Delete(Target(kindOf(match.groupValues[1]), said.folded.substring(match.range.last + 1).trim()))
    }

    private fun move(said: Said): Command? {
        val match = MOVE.find(said.folded) ?: return null
        val kind = match.groups[1]?.value?.let(::kindOf)
        val rest = said.folded.substring(match.range.last + 1)
        // "De las 7 a las 8": the new time is the tail that holds a time and nothing else.
        for (joint in TO.findAll(rest)) {
            val tail = rest.substring(joint.range.last + 1).trim()
            if (WhenParser.isWhollyTime(tail)) {
                return Command.Move(Target(kind, rest.substring(0, joint.range.first).trim(), last = kind == null), tail)
            }
        }
        return null
    }

    private fun list(said: Said): Command? {
        LIST.find(said.folded)?.let { match ->
            val rest = said.folded.substring(match.range.last + 1).trim()
            // "Tengo cita con el dentista" tells, "¿tengo cita el viernes?" asks.
            if (said.folded.startsWith("tengo") && rest.isNotEmpty() && !WhenParser.isWhollyTime(rest)) return null
            return Command.ListEntries(kindOf(match.groupValues[1]), rest)
        }
        val match = AGENDA_QUESTION.matchEntire(said.folded) ?: return null
        val day = match.groupValues[1]
        return if (WhenParser.isWhollyTime(day)) Command.ListEntries(null, day) else null
    }

    private fun timer(said: Said): Command? {
        val asked = TIMER.containsMatchIn(said.digits) || BARE_TIMER.matches(said.digits)
        if (!asked) return null
        val seconds = SpokenText.seconds(said.digits)
        return Command.Schedule(Draft(EntryKind.TIMER, null, seconds?.let(When::In)))
    }

    /** "Tengo cita con el dentista el viernes a las 10, apúntalo". */
    private fun noted(said: Said, now: LocalDateTime): Command? {
        val tail = NOTE_IT.find(said.folded) ?: return null
        val body = Said.of(said.original(0 until tail.range.first)) ?: return null
        val read = WhenParser.parse(body.folded, now, WhenParser.Style.REMINDER)
        val title = Titles.clean(body.kept(read.rest).replace(Regex("^tengo (?:una? )?", RegexOption.IGNORE_CASE), ""))
        return Command.Schedule(Draft(EntryKind.EVENT, title, read.moment, timeWords(body.folded, read.rest)))
    }

    private fun create(said: Said, now: LocalDateTime): Command? {
        val text = said.folded
        // The time may come first ("mañana a las 10 recuérdame…"), so the order starts after it.
        val leading = WhenParser.parse(text, now, WhenParser.Style.REMINDER).rest
        val start = leading.indices.firstOrNull { leading[it] && text[it].isLetterOrDigit() } ?: return null
        for (order in CREATE) {
            val kind = order.kind
            val match = order.regex.matchAt(text, start) ?: continue
            val style = if (kind == EntryKind.ALARM) WhenParser.Style.ALARM else WhenParser.Style.REMINDER
            val read = WhenParser.parse(text, now, style)
            if (order.needsTime && read.moment == null) continue
            val keep = BooleanArray(text.length) { read.rest[it] && it !in match.range }
            // "Cita con el dentista" keeps its noun; "un evento" says nothing about it.
            if (order.keepsNoun) match.groups[1]?.range?.forEach { keep[it] = true }
            return Command.Schedule(Draft(kind, Titles.clean(said.kept(keep)), read.moment, timeWords(text, read.rest)))
        }
        return null
    }

    private fun timeWords(text: String, rest: BooleanArray) = buildString {
        for (i in text.indices) if (!rest[i]) append(text[i]) else if (isNotEmpty() && last() != ' ') append(' ')
    }.trim()

    fun kindOf(noun: String): EntryKind? = when {
        "alarm" in noun -> EntryKind.ALARM
        "temporizador" in noun || "timer" in noun || "cuenta atras" in noun -> EntryKind.TIMER
        "recordatorio" in noun || "aviso" in noun || "reminder" in noun -> EntryKind.REMINDER
        noun.isEmpty() -> null
        else -> EntryKind.EVENT
    }

    private const val PUT =
        """(?:ponme|pon|poner(?:me)?|ponemos|ponnos|pongamos|crea(?:me)?|crear|anade(?:me)?|anadir|hazme|haz|programa(?:me)?|""" +
            """apunta(?:me)?|agenda(?:me)?|mete(?:me)?|quiero|necesito|set|create|add|make|put)"""
    private const val ARTICLE = """(?: (?:me )?(?:un|una|el|la|otro|otra|an?|the|another|new|nuevo|nueva))*"""
    private const val NOUNS =
        """(recordatorios?|avisos?|eventos?|alarmas?|citas?|reunion(?:es)?|temporizador(?:es)?|cuenta atras|reminders?|events?|alarms?|timers?|meetings?|appointments?)"""

    /** [needsTime] marks verbs that also say other things: "apunta que…" is an entry only with a time. */
    private class Order(val kind: EntryKind, pattern: String, val needsTime: Boolean = false, val keepsNoun: Boolean = false) {
        val regex = Regex(pattern)
    }

    // "Para la una" is the time, not the start of what it is for.
    private const val FOR = """(?: (?:para|de|que|to|for)\b(?! (?:la|las)\b))?"""

    private val CREATE = listOf(
        Order(
            EntryKind.ALARM,
            """(?:$PUT$ARTICLE )?(?:alarma|alarm)\b$FOR|(?:despiertame|despiertanos|despertarme|wake me(?: up)?)\b""",
        ),
        Order(
            EntryKind.REMINDER,
            """(?:$PUT$ARTICLE )?(?:recordatorio|aviso|reminder)\b$FOR|""" +
                """(?:recuerdame|recordar(?:me|nos)?|recuerdanos|acuerdame|hazme acordar(?:me)?|que no se me olvide|no me dejes olvidar(?:me)?|""" +
                """no dejes que (?:se )?me olvide|remind me|don't let me forget)\b(?: (?:de que|de|que|to|about|that)\b)?""",
        ),
        Order(EntryKind.REMINDER, """(?:avisame|avisarme|let me know)\b(?: (?:de que|de|que|to)\b)?""", needsTime = true),
        Order(EntryKind.EVENT, """$PUT$ARTICLE (?:evento|event)\b$FOR"""),
        Order(EntryKind.EVENT, """$PUT$ARTICLE (cita|reunion|appointment|meeting)\b""", keepsNoun = true),
        Order(EntryKind.EVENT, """(?:$PUT )?(?:en|al|in|to) (?:el |la |mi |my |the )?(?:calendario|agenda|calendar)\b(?: que\b)?"""),
        Order(EntryKind.EVENT, """(?:apunta(?:me)?|anota(?:me)?|agenda(?:me)?|anade|mete)\b(?: que\b)?(?: tengo\b)?""", needsTime = true),
    )

    private val TIMER = Regex("""^(?:$PUT\b.*|)\b(?:temporizador|timer|cuenta atras|countdown)\b""")
    private val BARE_TIMER = Regex(
        """(?:pon(?:me)?|cuenta|start|count) (?:\d+|una?|media) (?:horas?|minutos?|segundos?|hours?|minutes?|seconds?)(?: (?:y|and) (?:media|\d+ (?:minutos?|segundos?|minutes?|seconds?)))?""",
    )
    private val DELETE = Regex(
        """^(?:quita(?:me)?|borra(?:me)?|elimina(?:me)?|cancela(?:me)?|anula(?:me)?|desactiva(?:me)?|apaga(?:me)?|para|deten|""" +
            """quitar|borrar|eliminar|cancelar|remove|delete|cancel|turn off|switch off|stop|dismiss)""" +
            """(?: (?:el|la|los|las|mi|mis|ese|esa|todos|todas|un|una|the|my|all|that))* (?:\d+ minutes? )?$NOUNS\b""",
    )
    private val DELETE_LAST = Regex(
        """(?:quita|borra|elimina|cancela|anula)(?:me)?l[oa]|deshazlo|delete it|remove it|cancel it|undo(?: it| that)?""",
    )
    private val MOVE = Regex(
        """^(?:(?:cambia(?:me)?|mueve(?:me)?|pasa(?:me)?|retrasa(?:me)?|adelanta(?:me)?|cambiar|mover|move|change|reschedule)""" +
            """(?: (?:el|la|mi|ese|esa|the|my))? $NOUNS\b|(?:cambia|mueve|pasa|retrasa|adelanta)(?:me)?l[oa]\b|(?:move|change) it\b)""",
    )
    private val TO = Regex("""(?:^| )(?:a|al|para|to)(?= )""")
    private val LIST = Regex(
        """^(?:que|cuales|cuantos|cuantas|dime|lista|muestrame|ensename|tengo|hay|what|which|show|list|do i have)\b(?!.*\b(?:es|son|significa|funciona)\b)""" +
            """(?: (?:son|tengo|hay|mis|los|las|el|la|algun|alguna|puest[oa]s?|proxim[oa]s?|me|my|any|the|are|next))* $NOUNS\b""" +
            """(?: (?:tengo|hay|puest[oa]s?|pendientes?|activ[oa]s?|do i have|are set))*""",
    )
    private val AGENDA_QUESTION = Regex(
        """(?:que (?:tengo|hay)|tengo algo|what do i have)(?: (?:apuntado|pendiente|que hacer|en (?:el|la|mi) (?:calendario|agenda)))*(?: para)? (.+?)""" +
            """(?: (?:en (?:el|la|mi) (?:calendario|agenda)|apuntado))?""",
    )
    private val NOTE_IT = Regex(
        """,? (?:apuntalo|apuntamelo|anotalo|anotamelo|agendalo|ponlo en (?:el calendario|la agenda)|recuerdamelo|write it down)$""",
    )
    private val SECOND_ORDER = Regex(
        """,? (?:y|and)(?: luego| despues| then)? ((?:ponme|pon|creame|crea|quita|borra|cancela|recuerdame|despiertame|avisame|manda|mandale|dile|llama|abre|set|create|delete|remind me|open|call|text)\b.*)$""",
    )
}

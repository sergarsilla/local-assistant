package dev.localassistant.commands

import dev.localassistant.tools.ContactMatcher
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Something the user asked for that needs no language model to understand. */
sealed interface Command {
    /** Run [tool] with [arguments] and, if it worked, say [confirmation]. */
    data class Action(
        val tool: String,
        val arguments: Map<String, Any>,
        val confirmation: String,
        /** The name as said, which the tool may resolve to a contact or an app by another name. */
        val subject: String? = null,
    ) : Command

    /** The answer is already known. */
    data class Answer(val text: String) : Command

    /** Search the web for [query] and let the model answer from what comes back. */
    data class Lookup(val query: String) : Command

    /** Read what [app] shows and let the model answer from it. */
    /** Reads [app], first going to its [section] ("pedidos") when one was named. */
    data class Read(val app: String, val section: String? = null) : Command
}

/**
 * Recognises the handful of things people ask a phone assistant for all day - a timer, an alarm,
 * a route, a call, the time - straight from the words, in Spanish and English.
 *
 * A model small enough for a phone takes seconds to decide on a tool call and sometimes decides
 * wrong; these requests are regular enough to match exactly, so they are answered at once and
 * the model is kept for everything that is not. Anything this does not recognise with confidence
 * returns null and goes to the model as before.
 */
class CommandRouter {

    fun match(utterance: String, spanish: Boolean, now: LocalDateTime = LocalDateTime.now()): Command? {
        val said = Said.of(utterance) ?: return null
        // Actions before searches: "dile a Ana que tengo noticias" is a message, not the news.
        return showOnMap(said, spanish)
            ?: readApp(said)
            ?: inApp(said, spanish)
            ?: siteSearch(said, spanish)
            ?: timer(said, spanish)
            ?: cannotUndo(said, spanish)
            ?: reminder(said, spanish, now)
            ?: alarm(said, spanish, now)
            ?: navigate(said, spanish)
            ?: message(said, spanish)
            ?: call(said, spanish)
            ?: openApp(said, spanish)
            ?: clock(said, spanish, now)
            ?: sum(said, spanish)
            ?: searches(said)
    }

    private fun searches(said: Said): Command? = lookup(said) ?: recent(said)

    /**
     * One step in the app on screen, said as plainly as "toca Batería" or "vuelve atrás": the
     * model would only add seconds to it. Typing is left out, since "escribe a mamá" is a message.
     */
    private fun inApp(said: Said, spanish: Boolean): Command? {
        val done = if (spanish) "Hecho." else "Done."
        TAP.find(said.folded)?.let { match ->
            val target = said.original(match.groups[1]!!.range)
            if (target.split(' ').size > MAX_NAME_WORDS) return null
            return Command.Action("use_app", mapOf("action" to "tap", "target" to target), done)
        }
        if (BACK.matches(said.folded)) return Command.Action("use_app", mapOf("action" to "back"), done)
        SCROLL.find(said.folded)?.let { match ->
            val down = match.groups[1] != null
            return Command.Action("use_app", mapOf("action" to if (down) "scroll_down" else "scroll_up"), done)
        }
        return null
    }

    private fun readApp(said: Said): Command? {
        MY_THINGS_IN_APP.find(said.folded)?.let { match ->
            val app = said.original(match.groups[2]!!.range)
            if (app.split(' ').size <= MAX_NAME_WORDS) return Command.Read(app, section = match.groupValues[1])
        }
        val match = READ_APP.find(said.folded) ?: READ_NAMED_APP.find(said.folded) ?: READ_APP_EN.find(said.folded)
            ?: return null
        val app = said.original(match.groups[1]!!.range)
        return if (app.split(' ').size <= MAX_NAME_WORDS) Command.Read(app) else null
    }

    /**
     * Removing or asking about an alarm is not a request for one, and the clock app sets it
     * without showing anything: "quita la alarma de las 7" used to set one for seven.
     */
    private fun undoesOrAsks(said: Said) = UNDO.containsMatchIn(said.digits) || QUESTION.containsMatchIn(said.digits)

    /**
     * A question about how things stand now. A model answers these from memory, fluently and
     * wrongly - every one tested named a winner for "the latest Grand Prix" - so they are
     * searched for. Last in the chain: the time and the date are answered before getting here.
     */
    private fun recent(said: Said): Command? =
        if (RECENT_QUESTION.containsMatchIn(said.folded)) Command.Lookup(said.text) else null

    private fun timer(said: Said, spanish: Boolean): Command? {
        val reminder = REMIND_IN.containsMatchIn(said.digits)
        if (!reminder && !TIMER_WORD.containsMatchIn(said.digits)) return null
        if (undoesOrAsks(said)) return null
        val seconds = SpokenText.seconds(said.digits)?.takeIf { it <= MAX_TIMER_SECONDS } ?: return null
        val length = SpokenText.spokenDuration(seconds, spanish)
        return Command.Action(
            "set_timer",
            mapOf("seconds" to seconds),
            if (spanish) "Temporizador de $length en marcha." else "Timer set for $length.",
        )
    }

    /** A reminder on a day or at a time becomes a calendar entry the user confirms. */
    private fun reminder(said: Said, spanish: Boolean, now: LocalDateTime): Command? {
        val parsed = Reminder.parse(said.folded, now) ?: return if (Reminder.isRequest(said.folded) && !REMIND_IN.containsMatchIn(said.digits)) {
            // Left to guess, the model set "recuérdame comprar pan" for that very minute.
            Command.Answer(
                if (spanish) "¿Para cuándo? Dímelo con el día o la hora, por ejemplo: recuérdame mañana a las 5 comprar pan."
                else "When should I remind you? Say the day or time, for example: remind me tomorrow at 5 to buy bread.",
            )
        } else {
            null
        }
        val subject = Reminder.subject(said.kept(parsed.subject)) ?: if (spanish) "Recordatorio" else "Reminder"
        val locale = if (spanish) Locale("es", "ES") else Locale.ENGLISH
        val day = parsed.at.format(DateTimeFormatter.ofPattern(if (spanish) "EEEE d 'de' MMMM" else "EEEE, MMMM d", locale))
        val time = parsed.at.format(DateTimeFormatter.ofPattern("H:mm"))
        return Command.Action(
            "create_calendar_event",
            mapOf(
                "title" to subject,
                "date" to parsed.at.toLocalDate().toString(),
                "time" to "%02d:%02d".format(parsed.at.hour, parsed.at.minute),
                "duration_minutes" to REMINDER_MINUTES,
                "reminder" to parsed.isReminder,
            ),
            if (spanish) "Apuntado en tu calendario el $day a las $time: $subject." else "Added to your calendar on $day at $time: $subject.",
        )
    }

    private fun alarm(said: Said, spanish: Boolean, now: LocalDateTime): Command? {
        if (!ALARM_WORD.containsMatchIn(said.digits) || undoesOrAsks(said)) return null
        val day = Reminder.dayIn(said.folded, now)
        val today = now.toLocalDate()
        // The clock app's alarms only know a time of day; one for later than tomorrow is a reminder.
        if (day != null && day > today.plusDays(1)) {
            val at = ClockTime.parse(said.digits, day.atTime(7, 0)) ?: (7 to 0)
            val date = day.atTime(at.first, at.second)
            val locale = if (spanish) Locale("es", "ES") else Locale.ENGLISH
            val spoken = date.format(DateTimeFormatter.ofPattern(if (spanish) "EEEE d 'de' MMMM 'a las' H:mm" else "EEEE, MMMM d 'at' H:mm", locale))
            return Command.Action(
                "create_calendar_event",
                mapOf(
                    "title" to if (spanish) "Alarma" else "Alarm",
                    "date" to day.toString(),
                    "time" to "%02d:%02d".format(at.first, at.second),
                    "duration_minutes" to REMINDER_MINUTES,
                    "reminder" to true,
                ),
                if (spanish) "Las alarmas solo valen para las próximas 24 horas, así que lo he apuntado en tu calendario el $spoken."
                else "Alarms only cover the next 24 hours, so it went into your calendar for $spoken.",
            )
        }
        // "Mañana a las 7" is seven in the morning, not seven this evening.
        val reference = if (day != null && day > today) day.atStartOfDay() else now
        val (hour, minute) = ClockTime.parse(said.digits, reference) ?: return null
        val time = "%02d:%02d".format(hour, minute)
        val ringsTomorrow = hour * 60 + minute <= now.hour * 60 + now.minute
        return Command.Action(
            "set_alarm",
            mapOf("hour" to hour, "minute" to minute),
            when {
                spanish && ringsTomorrow -> "Alarma puesta para mañana a las $time."
                spanish -> "Alarma puesta para hoy a las $time."
                ringsTomorrow -> "Alarm set for $time tomorrow."
                else -> "Alarm set for $time today."
            },
        )
    }

    private fun navigate(said: Said, spanish: Boolean): Command? {
        val match = NAVIGATE.find(said.folded) ?: return null
        var destination = said.original(match.groups[1]!!.range)
        var mode = "driving"
        for ((suffix, travel) in TRAVEL_MODES) {
            val found = suffix.find(SpokenText.fold(destination)) ?: continue
            destination = destination.substring(0, found.range.first).trim()
            mode = travel
            break
        }
        if (destination.isBlank() || NOT_A_PLACE.containsMatchIn(SpokenText.fold(destination))) return null
        return Command.Action(
            "open_maps",
            mapOf("destination" to destination, "navigate" to true, "mode" to mode),
            if (spanish) "Abriendo la ruta a $destination." else "Opening directions to $destination.",
        )
    }

    private fun showOnMap(said: Said, spanish: Boolean): Command? {
        val match = SHOW_ON_MAP.find(said.folded) ?: return null
        val place = said.original(match.groups[1]!!.range)
        return Command.Action(
            "open_maps",
            mapOf("destination" to place, "navigate" to false),
            if (spanish) "Te enseño $place en el mapa." else "Showing $place on the map.",
        )
    }

    private fun siteSearch(said: Said, spanish: Boolean): Command? {
        val match = SITE_SEARCH.find(said.folded) ?: return null
        val query = said.original(match.groups[1]!!.range)
        val site = match.groups[2]!!.value
        val shown = SITE_NAMES.getValue(site)
        return Command.Action(
            "search_site",
            mapOf("site" to site, "query" to query),
            if (spanish) "Buscando $query en $shown." else "Searching $shown for $query.",
        )
    }

    private fun lookup(said: Said): Command? {
        LOOKUP.find(said.folded)?.let { return Command.Lookup(said.original(it.groups[1]!!.range)) }
        // News and weather are never something a model can know, so asking for them is a search.
        return if (CURRENT_AFFAIRS.containsMatchIn(said.folded)) Command.Lookup(said.text) else null
    }

    private fun message(said: Said, spanish: Boolean): Command? {
        groupMessage(said, spanish)?.let { return it }
        val match = MESSAGES.firstNotNullOfOrNull { it.find(said.folded) } ?: return null
        var recipient = said.original(match.groups[1]!!.range)
        var textRange = match.groups[2]!!.range
        val arguments = mutableMapOf<String, Any>()
        // "Escribe a Ana que llego tarde en WhatsApp": the app is a choice, not part of the message.
        VIA_APP.find(said.folded.substring(textRange.first, textRange.last + 1))?.let { via ->
            arguments["app"] = via.groupValues[1].let { if (it == "sms" || it == "mensaje") "sms" else "whatsapp" }
            textRange = textRange.first until textRange.first + via.range.first
        }
        VIA_APP.find(SpokenText.fold(recipient))?.let { via ->
            arguments["app"] = "whatsapp"
            recipient = recipient.substring(0, via.range.first).trim()
        }
        if (textRange.isEmpty()) return null
        val text = said.original(textRange).replaceFirstChar { it.uppercase() }
        if (!plausibleName(recipient)) return null
        return Command.Action(
            "send_message",
            mapOf("recipient" to recipient, "text" to text) + arguments,
            if (spanish) "Mensaje para $recipient preparado. Confírmalo en pantalla." else "Message to $recipient is ready. Confirm it on screen.",
            subject = recipient,
        )
    }

    /**
     * "Pregunta en el grupo Fútbol a qué hora quedamos": groups are WhatsApp chats, never contacts, and the
     * model read the group instead of writing to it.
     */
    private fun groupMessage(said: Said, spanish: Boolean): Command? {
        val match = GROUP_MESSAGE.find(said.folded) ?: return null
        val asking = match.groups[1]!!.value.startsWith("pregunta")
        val group = said.original(match.groups[2]!!.range)
        val body = match.groups[3] ?: match.groups[4]!!
        var text = said.original(body.range).trim().trimEnd('?', '.').replaceFirstChar { it.uppercase() }
        if (asking && !text.startsWith("¿")) text = "¿$text?"
        return Command.Action(
            "send_message",
            mapOf("recipient" to group, "text" to text, "app" to "whatsapp"),
            if (spanish) "Mensaje para $group preparado. Confírmalo en pantalla." else "Message to $group is ready. Confirm it on screen.",
            subject = group,
        )
    }

    private fun call(said: Said, spanish: Boolean): Command? {
        val match = CALL.find(said.folded) ?: return null
        val recipient = said.original(match.groups[1]!!.range)
        if (!plausibleName(recipient)) return null
        return Command.Action(
            "call_contact",
            mapOf("recipient" to recipient),
            if (spanish) "Abro el teléfono para llamar a $recipient." else "Opening the dialer to call $recipient.",
            subject = recipient,
        )
    }

    private fun openApp(said: Said, spanish: Boolean): Command? {
        val match = OPEN_APP.find(said.folded) ?: return null
        val name = said.original(match.groups[1]!!.range)
        if (name.split(' ').size > MAX_NAME_WORDS) return null
        return Command.Action(
            "open_app",
            mapOf("name" to name),
            if (spanish) "Abriendo $name." else "Opening $name.",
            subject = name,
        )
    }

    /** "me", "la atención", "him": the words after "call" or "tell" that are not a person. */
    private fun plausibleName(name: String): Boolean {
        val words = SpokenText.fold(name).split(' ')
        // "Mi padre" is a person; "mi" alone before anything else is not.
        if (words.size == 2 && words[0] in setOf("mi", "my") && words[1] in ContactMatcher.RELATIONS) return true
        return words.size <= MAX_NAME_WORDS && words.first() !in NOT_A_NAME
    }

    /**
     * No tool removes reminders, events or alarms yet. Left to the model, "quita el recordatorio y
     * ponme una alarma" created a new event and set an alarm for the current minute.
     */
    private fun cannotUndo(said: Said, spanish: Boolean): Command? {
        if (!UNDO_ENTRY.containsMatchIn(said.folded)) return null
        return Command.Answer(
            if (spanish) "Todavía no puedo borrar recordatorios, eventos ni alarmas: quítalo tú en la app de calendario o en el Reloj."
            else "I can't remove reminders, events or alarms yet: remove it in your calendar app or the Clock.",
        )
    }

    private fun clock(said: Said, spanish: Boolean, now: LocalDateTime): Command? = when {
        // The model said 11 November 2026 was a Sunday; it was a Wednesday. The calendar knows.
        WEEKDAY_QUESTION.containsMatchIn(said.folded) && Reminder.exactDate(said.digits, now.toLocalDate()) != null -> {
            val date = Reminder.exactDate(said.digits, now.toLocalDate())!!
            val today = now.toLocalDate()
            val locale = if (spanish) Locale("es", "ES") else Locale.ENGLISH
            val day = date.format(DateTimeFormatter.ofPattern(if (spanish) "d 'de' MMMM 'de' yyyy" else "MMMM d, yyyy", locale))
            val weekday = date.format(DateTimeFormatter.ofPattern("EEEE", locale))
            Command.Answer(
                when {
                    spanish && date < today -> "El $day fue $weekday."
                    spanish && date == today -> "Hoy, $day, es $weekday."
                    spanish -> "El $day será $weekday."
                    date < today -> "$day was a $weekday."
                    date == today -> "Today, $day, is $weekday."
                    else -> "$day will be a $weekday."
                },
            )
        }
        TIME_QUESTION.containsMatchIn(said.folded) -> {
            val time = now.format(DateTimeFormatter.ofPattern("H:mm"))
            Command.Answer(if (spanish) (if (now.hour == 1) "Es la $time." else "Son las $time.") else "It's $time.")
        }
        DATE_QUESTION.containsMatchIn(said.folded) -> {
            val locale = if (spanish) Locale("es", "ES") else Locale.ENGLISH
            val pattern = if (spanish) "EEEE, d 'de' MMMM 'de' yyyy" else "EEEE, d MMMM yyyy"
            val date = now.format(DateTimeFormatter.ofPattern(pattern, locale))
            Command.Answer(if (spanish) "Hoy es $date." else "Today is $date.")
        }
        else -> null
    }

    private fun sum(said: Said, spanish: Boolean): Command? {
        val expression = said.digits.replace(SUM_PREFIX, "")
        val value = Arithmetic.evaluate(expression) ?: return null
        val result = Arithmetic.format(value, spanish)
        return Command.Answer(if (spanish) "El resultado es $result." else "That's $result.")
    }

    /**
     * What was said, without the courtesy around it. [folded] lines up character by character
     * with the part of the original it came from, so names and places keep their own spelling.
     */
    private class Said(private val source: String, private val offset: Int, val folded: String) {
        val digits: String = SpokenText.digitize(folded)
        val text: String get() = original(folded.indices)

        fun original(range: IntRange) = source.substring(offset + range.first, offset + range.last + 1).trim()

        /** The original words at the folded positions marked in [keep], gaps closed with a space. */
        fun kept(keep: BooleanArray): String = buildString {
            var gap = false
            for (i in keep.indices) {
                if (keep[i]) {
                    if (gap && isNotEmpty()) append(' ')
                    append(source[offset + i])
                    gap = false
                } else {
                    gap = true
                }
            }
        }

        companion object {
            fun of(utterance: String): Said? {
                val folded = SpokenText.fold(utterance)
                val start = LEADING.find(folded)?.range?.last?.plus(1) ?: 0
                val end = TRAILING.find(folded, start)?.range?.first ?: folded.length
                if (end <= start) return null
                return Said(utterance, start, folded.substring(start, end))
            }

            private val LEADING = Regex(
                """^(?:[\s¿¡"']|(?:oye|hey|ok|okay|vale|venga|ay|pues|bueno|a ver|eh|mira|anda|entonces|hola|buenas|hello|hi|""" +
                    """por favor|porfa|please|""" +
                    """(?:me )?puedes|(?:me )?podrias|can you|could you|quiero que|necesito que)[,\s]+)*""",
            )
            private val TRAILING = Regex("""(?:[\s,]+(?:por favor|porfa|please|gracias|thanks|thank you))*[\s?!.]*$""")
        }
    }

    private companion object {
        const val MAX_TIMER_SECONDS = 86_400
        const val MAX_NAME_WORDS = 4

        val QUESTION = Regex(
            """^(?:que|como|cuanto|cuanta|cuantas|cuantos|cuando|por que|cual|cuales|donde|tengo|tienes|hay|habia|""" +
                """si|dime si|sabes si|what|how|when|why|which|where|is|are|was|were|do|does|did|have|has|can i|if)\b""",
        )
        val UNDO = Regex(
            // "Para" stops something only as the first word: "una alarma para ver las noticias".
            """^(?:para|pausa)\b|""" +
                """\b(?:quita(?:me)?|borra(?:me)?|apaga(?:me)?|cancela(?:me)?|elimina(?:me)?|deten|desactiva|""" +
                """quitar|borrar|apagar|cancelar|eliminar|parar|pausar|desactivar|no suena|no ha sonado|""" +
                """cancel|delete|remove|stop|pause|turn off|switch off|dismiss|snooze|disable|didn't|did not|doesn't|won't)\b""",
        )
        val NOT_A_PLACE = Regex(
            """^(?:ser|estar|tener|hacer|dormir|fin de mes|final de mes|la luna|un acuerdo|una conclusion|""" +
                """be|sleep|the next|next|the moon|the end)\b|\b(?:nivel|level|cancion|song|capitulo|chapter|pantalla|screen)\b""",
        )
        val NOT_A_NAME = setOf(
            "me", "mi", "te", "nos", "le", "les", "la", "lo", "el", "atencion", "him", "her", "them", "us", "it", "you",
            "a", "an", "the", "my", "someone", "alguien",
        )
        val TIMER_WORD = Regex("""\b(?:temporizador|timer|cuenta atras|countdown)\b""")
        val REMIND_IN = Regex("""^(?:avisame|avisa|despiertame|recuerdame|wake me(?: up)?|remind me) (?:en|dentro de|in) \S""")
        const val REMINDER_MINUTES = 15
        val ALARM_WORD = Regex("""\b(?:alarma|alarm|despiertame|despiertanos|wake me)\b""")

        val NAVIGATE = Regex(
            """^(?:(?:abre|open) (?:el |los |the )?(?:mapas?|maps|google maps)(?: y| and|,)? )?""" +
                """(?:(?:llevame|llevanos|guiame|navega|navegar|(?:pon(?:me)? |dame )?(?:la |una )?ruta|""" +
                """como (?:llego|llegar|voy|ir|se va|puedo (?:ir|llegar))|(?:dame )?indicaciones)""" +
                """ (?:(?:hasta|hacia|para ir a|para llegar a|para|en direccion a|a|al) )+""" +
                """|(?:navigate|take me|drive(?: me)?|(?:give me |get )?directions|route|how (?:do|can) i get|how to get) """ +
                """(?:to |towards ))(.+)$""",
        )
        val TRAVEL_MODES = listOf(
            Regex(""" (?:andando|caminando|a pie|walking|on foot|by foot)$""") to "walking",
            Regex(""" (?:en bici(?:cleta)?|by bike|by bicycle|cycling)$""") to "bicycling",
            Regex(""" (?:en transporte publico|en metro|en autobus|en bus|by transit|by public transport|by bus)$""") to "transit",
            Regex(""" (?:en coche|conduciendo|by car|driving)$""") to "driving",
        )
        val SHOW_ON_MAP = Regex(
            """^(?:ensename|muestrame|muestra|busca(?:me)?|show me|show|find) (.+?) """ +
                """(?:en (?:el |los )?(?:mapas?|maps|google maps)|(?:on|in) (?:the )?(?:map|maps))$""",
        )
        val LOOKUP = Regex(
            """^(?:busca(?:me)?|buscar|googlea|search(?: the web)?(?: for)?|look up|google)""" +
                """(?: en internet| en la web| en google| on the web| online)? (.+?)""" +
                """(?: en internet| en la web| en google| on the web| online)?$""",
        )
        // A word for "now" alone is not enough - "la última letra del abecedario" does not change -
        // so it has to come with something that does.
        val RECENT_QUESTION = Regex(
            """^(?:quien|que|cual|cuales|cuanto|cuanta|cuantos|cuantas|como (?:va|van|quedo|quedaron|esta|estan)|donde|""" +
                """who|what|which|how much|how many|where)\b.*""" +
                """\b(?:ultim[oa]s?|actual|actuales|actualmente|ahora mismo|hoy|esta semana|este ano|este mes|reciente|""" +
                """recientes|recientemente|latest|last|current|currently|today|right now|this week|this year|this month)\b.*""" +
                """\b(?:partido|carrera|gran premio|resultado|resultados|clasificacion|liga|mundial|campeon|campeonato|""" +
                """elecciones|presidente|presidenta|ministro|gobierno|papa|precio|precios|cotizacion|bolsa|euribor|bitcoin|""" +
                """noticia|noticias|version|actualizacion|episodio|capitulo|temporada|estreno|album|disco|terremoto|huelga|""" +
                """match|game|race|grand prix|result|results|standings|league|champion|election|president|prime minister|""" +
                """pope|price|prices|stock|news|version|update|episode|season|release|album|earthquake|strike)\b""",
        )
        // "Qué me ha dicho mamá en WhatsApp", "lee mis mensajes de Telegram", "what's new on Signal".
        val READ_APP = Regex(
            """^(?:lee(?:me)?|leer|mira|revisa|que (?:pone|hay|dice|tengo)|que me (?:ha|han) (?:dicho|escrito|mandado|puesto)|""" +
                """que mensajes tengo|tengo mensajes|read(?: me)?|check|what(?:'s| is| does| did)?(?: .{1,40}?)? (?:say|said|new)|""" +
                """any (?:new )?messages)\b.*? (?:en|de|in|on|from) (?:el |la |mi |mis |the |my )?""" +
                """(?:app (?:de |del )?|chats? (?:de |del )?|mensajes (?:de |del )?)?""" +
                """(whatsapp|telegram|signal|gmail|thunderbird|instagram|messages|mensajes|sms|discord|slack|outlook|proton ?mail|element)$""",
        )
        // Any app, as long as it is called an app: "lee la app de Ajustes y dime cuánto espacio
        // libre tengo". Without the word, "lee esto" or "revisa el correo" are left to the model.
        val READ_NAMED_APP = Regex(
            """^(?:lee(?:me)?|leer|revisa|mira en|que (?:pone|hay|dice|sale) en|read|check) """ +
                """(?:la |the )?(?:app(?:licacion)?|application) (?:de |del |of )?(.+?)(?: (?:y|and) .+)?$""",
        )
        // "Cómo van mis pedidos de AliExpress" was searched on the web; only the app knows.
        val MY_THINGS_IN_APP = Regex(
            """\bmis (pedidos|compras|envios|paquetes|devoluciones|reservas|vuelos|billetes|entradas|facturas|""" +
                """recibos|mensajes|notificaciones|tareas|notas) (?:de|en|del) (?:la app de |la aplicacion de )?([a-z0-9][\w .&-]{1,30}?)\??$""",
        )
        // "Read the Settings app and tell me how much space is free".
        val READ_APP_EN = Regex("""^(?:read|check) (?:the |my )?(.+?) app(?: (?:and|to) .+)?$""")
        val TAP = Regex(
            """^(?:toca(?:me)?|pulsa(?:me)?|presiona|dale (?:a|al)|tap|press|click(?: on)?|hit) """ +
                """(?:en |sobre |on )?(?:el boton (?:de |del )?|la opcion (?:de )?|the button |the option |the )?(.+)$""",
        )
        val BACK = Regex("""(?:(?:vuelve|ve|volver|ir) (?:hacia )?atras|atras|go back|back)""")
        val SCROLL = Regex(
            """^(?:(baja|desliza(?: hacia)? abajo|scroll down|sigue bajando)|sube|desliza(?: hacia)? arriba|scroll up)""" +
                """(?: (?:un poco|mas|la pantalla|a bit|more))?$""",
        )
        val SITE_NAMES = mapOf("youtube" to "YouTube", "amazon" to "Amazon", "aliexpress" to "AliExpress", "wikipedia" to "Wikipedia")
        val SITE_SEARCH = Regex(
            """^(?:(?:abre|abreme|open) (?:youtube|amazon|aliexpress|wikipedia) (?:y|and) )?""" +
                """(?:busca(?:me)?|buscar|pon(?:me)?|reproduce|ensename|muestrame|encuentrame|""" +
                """search(?: for)?|find|look up|play|show me) (?:(?:un |el |a |the )?videos? (?:de |sobre |of |about )?)?""" +
                """(.+?) (?:en|on|in) (youtube|amazon|aliexpress|wikipedia)$""",
        )
        val CURRENT_AFFAIRS = Regex(
            """\b(?:noticias|titulares|news|headlines|pronostico|forecast|weather)\b|""" +
                """\bque tiempo (?:hace|hara|va a hacer|va a ser|hay|tendremos|nos espera)\b|""" +
                """\b(?:el )?tiempo (?:de |para |que hara )?(?:hoy|manana|esta semana|este fin de semana)\b|""" +
                """\b(?:va a|will it) (?:llover|nevar|rain|snow)\b|""" +
                """\b(?:temperatura|temperature) (?:en|de|hoy|manana|fuera|ahora|in|today|tomorrow|outside|now)\b""",
        )
        // The group's name ends where the message starts: at "que" or at a question word.
        val GROUP_MESSAGE = Regex(
            """^(pregunta(?:le|les)?|di(?:le|les)?|escribe(?:le|les)?|pon(?:le)?|manda(?:le)?|envia(?:le)?) (?:en|al|a|por) (?:el )?(?:grupo|chat)""" +
                """(?: de whatsapp| del whatsapp)?(?: de| del)? (.+?)(?: de whatsapp| en whatsapp| por whatsapp)?""" +
                """ (?:(?:que|si) (.+)|((?:donde|cuando|como|quien|cuanto|cuantos|a que|por que|que)\b.*))$""",
        )
        val UNDO_ENTRY = Regex(
            """^(?:quita(?:me)?|borra(?:me)?|elimina(?:me)?|cancela(?:me)?|anula|desactiva|remove|delete|cancel|turn off)\b""" +
                """.*\b(?:recordatorios?|eventos?|alarmas?|citas?|reminders?|events?|alarms?)\b""",
        )
        val WEEKDAY_QUESTION = Regex(
            """\bque dia (?:de la semana )?(?:fue|es|era|sera|cae|cayo|caera)\b|""" +
                """\b(?:what day (?:of the week )?(?:was|is|will be)|which day (?:was|is))\b""",
        )
        val VIA_APP = Regex(""",? (?:en|por|por el|via) (whatsapp|wasap|guasap|sms|mensaje)$""")
        val MESSAGES = listOf(
            Regex(
                """^(?:envia(?:le)?|manda(?:le)?|escribe(?:le)?|pon(?:le)?) (?:un |una )?(?:mensaje|sms|whatsapp|wasap|guasap|texto) """ +
                    """(?:a |al |para )(.+?)(?: diciendo(?:le)? que | diciendo(?:le)? | que diga | que ponga | con el texto |: |, )(.+)$""",
            ),
            Regex("""^(?:dile|escribe(?:le)?|contesta(?:le)?|responde(?:le)?) (?:a |al )(.+?) que (.+)$"""),
            Regex(
                """^(?:send|write)(?: an?)? (?:message|text|sms|whatsapp)(?: message)? to (.+?)""" +
                    """(?: saying that | saying | that says |: |, )(.+)$""",
            ),
            Regex("""^(?:text|message|tell) (.+?) (?:saying that |saying |that )(.+)$"""),
        )
        // Spanish needs the "a": "llama la atención" is not a call.
        val CALL = Regex(
            """^(?:(?:llama(?:me)?|llamar|telefonea|haz una llamada) (?:a la |a |al )|(?:call|phone|dial) (?:to )?)(.+)$""",
        )
        val OPEN_APP = Regex(
            """^(?:abre(?:me)?|abrir|lanza|ejecuta|inicia|open|launch|start|run) """ +
                """(?:(?:la app|la aplicacion|the app|el|la|los|las|the) )*(.+?)(?: app)?$""",
        )
        val TIME_QUESTION = Regex(
            """^(?:que hora (?:es|tenemos)|dime la hora|what time is it|what's the time|what is the time)(?: ahora(?: mismo)?| now| right now)?$""",
        )
        val DATE_QUESTION = Regex(
            """^(?:que dia es(?: hoy)?|a que (?:dia )?estamos(?: hoy)?|que fecha es(?: hoy)?|""" +
                """what day is it(?: today)?|what's the date(?: today)?|what is the date(?: today)?|what's today's date)$""",
        )
        val SUM_PREFIX = Regex(
            """^(?:cuanto (?:es|son|da|dan|hacen|vale)|calcula(?:me)?|dime cuanto es|""" +
                """what is|what's|whats|calculate|compute|how much is) """,
        )
    }
}

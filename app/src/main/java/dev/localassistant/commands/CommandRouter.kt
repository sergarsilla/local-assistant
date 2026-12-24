package dev.localassistant.commands

import dev.localassistant.tools.ContactMatcher
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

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
        if (REFUSAL.containsMatchIn(said.folded)) return Command.Answer(if (spanish) "Vale, no hago nada." else "OK, I won't.")
        return showOnMap(said, spanish)
            ?: fact(said)
            ?: readApp(said)
            ?: inApp(said, spanish)
            ?: siteSearch(said, spanish)
            ?: ScheduleParser.parse(said, now)
            ?: navigate(said, spanish)
            ?: message(said, spanish)
            ?: call(said, spanish)
            ?: openResult(said)
            ?: openApp(said, spanish)
            ?: clock(said, spanish, now)
            ?: sum(said, spanish)
            ?: searches(said)
    }

    private fun fact(said: Said): Command? = when {
        BATTERY_QUESTION.containsMatchIn(said.folded) -> Command.Fact(DeviceFact.BATTERY)
        STORAGE_QUESTION.containsMatchIn(said.folded) -> Command.Fact(DeviceFact.STORAGE)
        else -> null
    }

    private fun openResult(said: Said): Command? {
        val match = OPEN_RESULT.matchEntire(said.folded) ?: return null
        val ordinal = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty()
        return Command.OpenResult(ORDINALS.indexOfFirst { ordinal in it }.coerceAtLeast(0))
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
            ?: return if (READ_MESSAGES.containsMatchIn(said.folded)) Command.Read(null) else null
        val app = said.original(match.groups[1]!!.range)
        return if (app.split(' ').size <= MAX_NAME_WORDS) Command.Read(app) else null
    }

    /**
     * A question about how things stand now. A model answers these from memory, fluently and
     * wrongly - every one tested named a winner for "the latest Grand Prix" - so they are
     * searched for. Last in the chain: the time and the date are answered before getting here.
     */
    private fun recent(said: Said): Command? =
        if (RECENT_QUESTION.containsMatchIn(said.folded)) Command.Lookup(said.text) else null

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
        // "Que le diga a Luis…", "que si viene": reported speech has to be turned round first.
        if (!plausibleName(recipient) || REPORTED.containsMatchIn(SpokenText.fold(text))) return null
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
        GROUP_LAST.matchEntire(said.folded)?.let { match ->
            val text = said.original(match.groups[1]!!.range)
            return toGroup(said.original(match.groups[2]!!.range), "¿${text.replaceFirstChar { it.uppercase() }}?", spanish)
        }
        val match = GROUP_MESSAGE.find(said.folded) ?: return null
        val asking = match.groups[1]!!.value.startsWith("pregunta")
        val group = said.original(match.groups[2]!!.range)
        val body = match.groups[3] ?: match.groups[4]!!
        var text = said.original(body.range).trim().trimEnd('?', '.').replaceFirstChar { it.uppercase() }
        if (asking && !text.startsWith("¿")) text = "¿$text?"
        return toGroup(group, text, spanish)
    }

    private fun toGroup(group: String, text: String, spanish: Boolean) = Command.Action(
        "send_message",
        mapOf("recipient" to group, "text" to text, "app" to "whatsapp"),
        if (spanish) "Mensaje para $group preparado. Confírmalo en pantalla." else "Message to $group is ready. Confirm it on screen.",
        subject = group,
    )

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
        // "Abre la ventana que hace calor", "abre YouTube y ponme…": more than an app's name.
        if (name.split(' ').size > MAX_NAME_WORDS || MORE_THAN_A_NAME.containsMatchIn(SpokenText.fold(name))) return null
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

    private fun clock(said: Said, spanish: Boolean, now: LocalDateTime): Command? = when {
        // The model said 11 November 2026 was a Sunday; it was a Wednesday. The calendar knows.
        WEEKDAY_QUESTION.containsMatchIn(said.folded) && WhenParser.exactDate(said.digits, now.toLocalDate()) != null -> {
            val date = WhenParser.exactDate(said.digits, now.toLocalDate())!!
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

    private companion object {
        const val MAX_NAME_WORDS = 4

        val NOT_A_PLACE = Regex(
            """^(?:ser|estar|tener|hacer|dormir|fin de mes|final de mes|la luna|un acuerdo|una conclusion|""" +
                """be|sleep|the next|next|the moon|the end)\b|\b(?:nivel|level|cancion|song|capitulo|chapter|pantalla|screen)\b""",
        )
        val NOT_A_NAME = setOf(
            "me", "mi", "te", "nos", "le", "les", "la", "lo", "el", "atencion", "him", "her", "them", "us", "it", "you",
            "a", "an", "the", "my", "someone", "alguien", "siri", "alexa", "google",
        )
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
        /** "Qué me ha escrito Ana": what someone said, wherever messages are read. */
        val READ_MESSAGES = Regex(
            """^(?:que me (?:ha|han) (?:dicho|escrito|mandado|puesto|contestado)|que (?:mensajes|whatsapps) tengo|""" +
                """(?:lee(?:me)?|leer) (?:mis|los) (?:ultimos )?(?:mensajes|whatsapps)|tengo (?:algun )?mensajes?)\b""",
        )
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
        // "Pregunta dónde estáis por el grupo de los primos": the group at the end.
        val GROUP_LAST = Regex(
            """pregunta(?:le|les)? ((?:donde|cuando|como|quien|cuanto|cuantos|a que|por que|que|si)\b.*?) (?:en|por|al) (?:el )?(?:grupo|chat)""" +
                """(?: de whatsapp| del whatsapp)?(?: de| del)? (.+?)(?: de whatsapp| en whatsapp| por whatsapp)?""",
        )
        // The group's name ends where the message starts: at "que" or at a question word.
        val GROUP_MESSAGE = Regex(
            """^(pregunta(?:le|les)?|di(?:le|les)?|escribe(?:le|les)?|pon(?:le)?|manda(?:le)?|envia(?:le)?) (?:en|al|a|por) (?:el )?(?:grupo|chat)""" +
                """(?: de whatsapp| del whatsapp)?(?: de| del)? (.+?)(?: de whatsapp| en whatsapp| por whatsapp)?""" +
                """ (?:(?:que|si) (.+)|((?:donde|cuando|como|quien|cuanto|cuantos|a que|por que|que)\b.*))$""",
        )
        /** "No me pongas ninguna alarma": an order not to do something. */
        val REFUSAL = Regex("""^(?:no|don't|do not) (?:me |le |la |lo |nos )?(?:pongas|llames|abras|mandes|envies|escribas|crees|apuntes|borres|quites|set|call|open|send|delete)\b(?!.*\bolvid)""")
        val BATTERY_QUESTION = Regex(
            """^(?:abre (?:los )?ajustes,? .*|entra en (?:los )?ajustes .*)?(?:cuanta|que|que porcentaje de|nivel de|how much) (?:porcentaje de )?(?:bateria|battery)\b(?!.*\b(?:tiene|lleva|es|dura|usa)\b)|""" +
                """^(?:abre|entra en) (?:los )?ajustes\b.*\bbateria\b.*\b(?:porcentaje|cuanta)\b|^how much (?:battery|charge)\b|\bcuanto (?:me )?queda de bateria\b""",
        )
        val STORAGE_QUESTION = Regex(
            """\bcuant[oa] (?:espacio|almacenamiento|memoria)(?: libre)? (?:libre )?(?:tengo|me queda|queda|hay)(?: libre)?(?: en el (?:movil|telefono))?$|""" +
                """^how much (?:free )?(?:space|storage) (?:do i have|is left|is free)\b""",
        )
        val OPEN_RESULT = Regex(
            """(?:abre(?:me)?|open) (?:el |la |the )?(?:(primer|segund|tercer|cuart|first|second|third|fourth)[oa]? )?""" +
                """(?:enlace|link|resultado|pagina|result)(?: (uno|dos|tres|cuatro|one|two|three|four|\d))?""",
        )
        val ORDINALS = listOf(
            setOf("primer", "first", "uno", "one", "1"), setOf("segund", "second", "dos", "two", "2"),
            setOf("tercer", "third", "tres", "three", "3"), setOf("cuart", "fourth", "cuatro", "four", "4"),
        )
        val WEEKDAY_QUESTION = Regex(
            """\bque dia (?:de la semana )?(?:fue|es|era|sera|cae|cayo|caera)\b|""" +
                """\b(?:what day (?:of the week )?(?:was|is|will be)|which day (?:was|is))\b""",
        )
        val REPORTED = Regex("""^(?:le|les|se|si|te)\b""")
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
            """^(?:(?:llama(?:me)?|llamar|telefonea|haz una llamada) (?:a la |a |al )|(?:llames|llamar) a (?=\S)|(?:marca|marcar) (?:el )?(?=[\d+])|(?:call|phone|dial) (?:to )?)(.+?)(?: en (?:altavoz|manos libres))?$""",
        )
        val OPEN_APP = Regex(
            """^(?:abre(?:me)?|abrir|lanza|ejecuta|inicia|entra en|saca(?:me)?|open|launch|start|run) """ +
                """(?:(?:la app|la aplicacion|the app|el|la|los|las|the|de|del) )*(.+?)(?: app)?$""",
        )
        val MORE_THAN_A_NAME = Regex("""\b(?:que|y|and|en|in|chat|para|por)\b""")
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

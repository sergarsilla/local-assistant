package dev.localassistant.commands

import java.time.LocalDateTime
import org.json.JSONObject

/**
 * The form the language model fills in for an order the router did not recognise. It only says
 * what kind of order it is and copies the words that matter; working out dates, acting and
 * reporting stay with the app, and whatever comes out of here is confirmed by the user first.
 */
internal object RequestForm {

    val INSTRUCTIONS = """
        Classify one sentence said to a phone assistant and copy its words. Never compute dates: copy them as said into "when".
        alarm: ring at a time. timer: countdown. reminder: remember something. event: appointment for the calendar.
        change, delete, list: an existing alarm, reminder or event.
        message: tell or ask another person or group something. call: phone someone. open: open an app. navigate: go to a place. device: switch a phone setting on or off.
        chat: anything else: questions, stories, noise, things that already happened or are not wanted.
        "who" is the person or group. "what" is the task, app or place; for a message, the text to send, addressed to that person. Leave empty what was not said.
        "despiértame el martes a las seis" -> {"intent":"alarm","who":"","what":"","when":"el martes a las seis"}
        "el jueves fui al cine con Marta" -> {"intent":"chat","who":"","what":"","when":""}
        "ábreme la cámara, que quiero hacer una foto" -> {"intent":"open","who":"","what":"cámara","when":""}
        "coméntale a Luis que ya he salido" -> {"intent":"message","who":"Luis","what":"Ya he salido","when":""}
        "pregúntale a Luis si llega hoy" -> {"intent":"message","who":"Luis","what":"¿Llegas hoy?","when":""}
        "pregunta en los Vecinos cuándo es la junta" -> {"intent":"message","who":"Vecinos","what":"¿Cuándo es la junta?","when":""}
        "dile a Marta que me traiga el libro" -> {"intent":"message","who":"Marta","what":"Tráeme el libro","when":""}
    """.trimIndent()

    val SCHEMA = """
        {"type":"object","properties":{
        "intent":{"type":"string","enum":["alarm","timer","reminder","event","change","delete","list","message","call","open","navigate","device","chat"]},
        "who":{"type":"string"},"what":{"type":"string"},"when":{"type":"string"}},
        "required":["intent","who","what","when"],"additionalProperties":false}
    """.trimIndent().replace("\n", "")

    /**
     * Whether [utterance] could be an order at all. It only spares the model a look at plain
     * questions and noise; it never decides what the order is.
     */
    fun worthFilling(utterance: String): Boolean {
        val folded = Said.of(utterance)?.folded ?: return false
        return CUE.containsMatchIn(folded) && !NOT_AN_ORDER.containsMatchIn(folded) && folded.length <= MAX_ORDER_CHARS
    }

    /** What [form] asks for, or null when it is only conversation or does not match what was said. */
    fun read(form: String, utterance: String, spanish: Boolean, now: LocalDateTime): Command? {
        val json = runCatching { JSONObject(form) }.getOrNull() ?: return null
        val said = Said.of(utterance)?.folded ?: return null
        val who = json.optString("who").trim()
        val what = json.optString("what").trim()
        val whenWords = SpokenText.fold(json.optString("when").trim())
        // A word the user never said is the model's invention, not an order.
        if (!isFrom(who, said) || !isFrom(whenWords, said)) return null
        // "Quítame de en medio esa alarma" came back as a change; the verb leaves no doubt.
        val intent = json.optString("intent").let { if (it == "change" && REMOVE_VERB.containsMatchIn(said)) "delete" else it }
        if (intent != "message" && !isFrom(what, said)) return null
        return when (intent) {
            "alarm" -> schedule(EntryKind.ALARM, what, whenWords, said, now)
            "timer" -> schedule(EntryKind.TIMER, what, whenWords, said, now)
            "reminder" -> schedule(EntryKind.REMINDER, what, whenWords, said, now)
            "event" -> schedule(EntryKind.EVENT, what, whenWords, said, now)
            "delete" -> Command.Delete(target(what, "$who $whenWords"))
            "change" -> if (WhenParser.isWhollyTime(whenWords)) {
                Command.Move(target(what, who), whenWords)
            } else {
                Command.Answer(
                    if (spanish) "Dime cuál cambio y para cuándo, por ejemplo: cambia la alarma de las 7 a las 8."
                    else "Tell me which one and when, for example: change the 7 o'clock alarm to 8.",
                )
            }
            "list" -> Command.ListEntries(ScheduleParser.kindOf(SpokenText.fold(what)).takeIf { NOUN.containsMatchIn(SpokenText.fold(what)) }, whenWords)
            "message" -> message(who, what, said, spanish)
            "call" -> action("call_contact", "recipient", who.ifEmpty { what }, spanish, "Abro el teléfono para llamar a %s", "Open the dialer to call %s")
            "open" -> action("open_app", "name", what.ifEmpty { who }, spanish, "Abro %s", "Open %s")
            "navigate" -> action("open_maps", "destination", what.ifEmpty { who }, spanish, "Abro la ruta a %s", "Open directions to %s")
            "device" -> Command.Answer(
                if (spanish) "Eso no puedo cambiarlo yo: está en los ajustes rápidos o en Ajustes." else "I can't change that myself: it is in Quick Settings or in Settings.",
            )
            else -> null
        }
    }

    private fun schedule(kind: EntryKind, what: String, whenWords: String, said: String, now: LocalDateTime): Command {
        val style = if (kind == EntryKind.ALARM) WhenParser.Style.ALARM else WhenParser.Style.REMINDER
        // From the whole sentence first: the model copied "mañana" and left out its "a las once".
        val moment = WhenParser.parse(said, now, style).moment
            ?: whenWords.takeIf { it.isNotEmpty() }?.let { WhenParser.parse(it, now, style, wholeIsTime = true).moment }
        val title = titleFrom(what, now, style)
        return Command.Schedule(Draft(kind, title, moment, whenWords), confirm = true)
    }

    /** What the entry is about: [what] without the time or the asking the model copied along with it. */
    private fun titleFrom(what: String, now: LocalDateTime, style: WhenParser.Style): String? {
        val said = Said.of(what) ?: return null
        val timeless = said.kept(WhenParser.parse(said.folded, now, style).rest)
        return Titles.clean(timeless.replace(ASKING_VERB, ""))?.takeUnless { ENTRY_ITSELF.containsMatchIn(SpokenText.fold(it)) }
    }

    private fun target(what: String, more: String): Target {
        val folded = SpokenText.fold(what)
        val noun = NOUN.find(folded)?.value
        val words = folded.replace(NOUN, " ").replace(EDIT_VERB, "") + " " + SpokenText.fold(more)
        return Target(noun?.let(ScheduleParser::kindOf), words.trim(), last = noun == null && Titles.words(words).isEmpty())
    }

    private fun message(who: String, copied: String, said: String, spanish: Boolean): Command? {
        if (who.isEmpty() || copied.isEmpty()) return null
        val text = asWritten(copied, isQuestion = ASKS_SOMEONE.containsMatchIn(said))
        val recipient = who.replace(Regex("^(?:el |la )?(?:grupo|chat) (?:de )?", RegexOption.IGNORE_CASE), "")
        val group = Regex("""\bgrupo\b|\bgroup\b""").containsMatchIn(said)
        val app = when {
            group || Regex("""\b(?:whatsapp|wasap|guasap)\b""").containsMatchIn(said) -> mapOf("app" to "whatsapp")
            Regex("""\bsms\b""").containsMatchIn(said) -> mapOf("app" to "sms")
            else -> emptyMap()
        }
        return Command.Action(
            "send_message",
            mapOf("recipient" to recipient, "text" to text) + app,
            if (spanish) "Mensaje para $recipient preparado. Confírmalo en pantalla." else "Message to $recipient is ready. Confirm it on screen.",
            subject = recipient,
            question = if (spanish) "Escribo a $recipient: «$text»" else "Write to $recipient: “$text”",
        )
    }

    /** "Si llega hoy", asked of someone, is sent as "¿Llega hoy?" when the model did not turn it round. */
    private fun asWritten(copied: String, isQuestion: Boolean): String {
        val text = copied.trim().replaceFirstChar { it.uppercase() }
        if (!isQuestion || '?' in text) return text
        return "¿" + text.replace(Regex("^si\\s+", RegexOption.IGNORE_CASE), "").replaceFirstChar { it.uppercase() }.trimEnd('.') + "?"
    }

    private fun action(tool: String, argument: String, value: String, spanish: Boolean, es: String, en: String): Command? {
        if (value.isEmpty()) return null
        val sentence = (if (spanish) es else en).format(value)
        return Command.Action(tool, mapOf(argument to value), "$sentence.", subject = value, question = sentence)
    }

    /** Every word of [copied] was said, allowing for the ending: "llamar" for "llama". */
    private fun isFrom(copied: String, said: String): Boolean {
        val heard = Titles.words(said)
        return Titles.words(copied).all { word -> heard.any { it == word || (word.length >= STEM && it.length >= STEM && it.take(STEM) == word.take(STEM)) } }
    }

    private const val STEM = 4

    /** An order is a sentence or two; a minute of someone talking is a video in the background. */
    private const val MAX_ORDER_CHARS = 160

    private val NOUN = Regex("""\b(?:recordatorios?|avisos?|eventos?|alarmas?|citas?|reunion(?:es)?|temporizador(?:es)?|reminders?|events?|alarms?|timers?|meetings?|appointments?)\b""")
    private val ENTRY_ITSELF = Regex("""\b(?:alarmas?|recordatorios?|temporizador|evento|alarm|reminder|timer|event)\b""")
    private val ASKING_VERB = Regex("""^\s*(?:que )?(?:me )?(?:av[ií]s|recu[eé]rd|record|acu[eé]rd|ap[uú]nt|an[oó]t|despi[eé]rt|despert|remind|wake)\p{L}*(?:\s|$)""", RegexOption.IGNORE_CASE)
    private val ASKS_SOMEONE = Regex("""\bpregunt""")
    private val REMOVE_VERB = Regex("""\b(?:quit|borr|elimin|cancel|anul|remov|delet)""")
    private val EDIT_VERB = Regex("""^\s*(?:quita|borra|elimina|cancela|cambia|mueve|pasa|remove|delete|cancel|change|move)\w*\s""")

    private val NOT_AN_ORDER = Regex(
        """^(?:no|nunca|jamas|don't|do not|never)\b(?!.*\bolvid)|^(?:si|if)\b|^(?:ayer|anoche|anteayer|el otro dia|yesterday|last night)\b|""" +
            """^(?:que es|que son|como funciona|por que|quien|what is|what are|how does|why|who)\b""",
    )

    // Stems, so any form of the verb counts: "recordar", "recuérdamelo", "avisadme".
    private val CUE = Regex(
        """\b(?:recuerd|recordar|recordat|acuerd|olvid|alarma|despiert|despert|temporiz|cuenta atras|avis[ae]|apunt|anota|agend|calendari|evento|cita|reunion|""" +
            """dile|diles|digas|dirle|manda|mande|envi[ae]|escrib|pregunt|respond|contest|coment|whatsapp|wasap|guasap|mensaje|sms|""" +
            """llam[ae]|telefone|marca|abr[ei]|entra|entre|saca|saque|pon(?:me|le|nos|er|ga|gas)?\b|lleva|lleve|ruta|navega|""" +
            """quita|quite|borr|elimin|cancel|cambi|muev|retras|adelant|activ|desactiv|enciend|apag|sube|baja|silenci|""" +
            """remind|alarm|wake|timer|calendar|appointment|meeting|tell|text|send|write|ask|call|open|launch|navigate|take me|delete|remove|cancel|change|move|turn)""",
    )
}

/** A short yes or no to a card on screen. */
internal object Consent {
    fun isYes(utterance: String) = YES.matches(fold(utterance))

    fun isNo(utterance: String) = NO.matches(fold(utterance))

    private fun fold(text: String) = SpokenText.fold(text).trim(' ', '.', ',', '!', '¡', '?', '¿')

    // "See" is how the recogniser writes a "sí" it took for English.
    private const val YES_WORD = "si|see|vale|ok|okay|okey|claro|venga|dale|perfecto|correcto|eso es|adelante|confirma(?:lo)?|confirmar|hazlo|ponla|ponlo|por favor|yes|yeah|yep|sure|do it|confirm|please"
    private val YES = Regex("""(?:$YES_WORD)(?:[ ,.]+(?:$YES_WORD))*""")
    private const val NO_WORD = "no|nada|dejalo|dejala|deja|cancela(?:lo)?|cancelar|olvidalo|mejor no|para|gracias|descarta(?:lo)?|never mind|cancel|nope|stop|thanks"
    private val NO = Regex("""(?:$NO_WORD)(?:[ ,.]+(?:$NO_WORD))*""")
}

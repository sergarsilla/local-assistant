package dev.localassistant.llm

import java.text.Normalizer

/**
 * Spots a reply that says something was done on the phone. When no tool ran in that turn, the
 * claim is false: the model told the user it had cancelled an event, set an alarm and texted
 * someone without doing any of it.
 */
internal object FalseClaim {
    private val CLAIM = Regex(
        """\b(?:(?:ya )?(?:te |le |lo |la |les )?he (?:puesto|creado|cancelado|borrado|quitado|eliminado|enviado|mandado|""" +
            """apuntado|programado|anadido|agregado|abierto|llamado|configurado|activado|desactivado|escrito|respondido|""" +
            """contestado|guardado|cambiado|preguntado|pregunte)|""" +
            """ya (?:te |le |lo |la )?(?:mande|envie|puse|cree|quite|borre|cancele|apunte|escribi|conteste|respondi)|""" +
            """(?:creo|pongo|programo|apunto|anado|mando|envio) (?:un|una|el|la|tu) (?:evento|alarma|recordatorio|mensaje|cita)|""" +
            """(?:alarma|recordatorio|evento|mensaje) (?:puesto|puesta|creado|creada|enviado|cancelado|borrado)|""" +
            """i(?: have|'ve)? (?:set|created|sent|cancelled|canceled|deleted|removed|added|scheduled|opened)|""" +
            """(?:alarm|reminder|event|message) (?:set|created|sent|cancelled|deleted))\b""",
    )

    fun of(reply: String): Boolean = CLAIM.containsMatchIn(fold(reply))

    fun correction(spanish: Boolean) =
        if (spanish) {
            "Perdona, no es verdad: no lo he hecho. No he podido hacerlo desde aquí; dímelo de otra forma o hazlo tú en la app."
        } else {
            "Sorry, that isn't true: I didn't do it. I couldn't do that from here; ask me another way or do it in the app."
        }

    private fun fold(text: String) =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
}

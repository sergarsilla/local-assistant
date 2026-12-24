package dev.localassistant.llm

import java.text.Normalizer

/**
 * Spots a reply that says something was done on the phone. The model has no way to do anything
 * there, so such a sentence is false whenever it is the one writing it.
 */
internal object FalseClaim {
    private val CLAIM = Regex(
        """\b(?:(?:ya )?(?:te |le |lo |la |les )?he (?:puesto|creado|cancelado|borrado|quitado|eliminado|enviado|mandado|""" +
            """apuntado|programado|anadido|agregado|abierto|llamado|configurado|activado|desactivado|escrito|respondido|""" +
            """contestado|guardado|cambiado|preguntado|pregunte|avisado|encendido|apagado|agendado|reservado|comprado)|""" +
            """ya (?:te |le |lo |la )?(?:mande|envie|puse|cree|quite|borre|cancele|apunte|escribi|conteste|respondi)|""" +
            """(?:creo|pongo|programo|apunto|anado|mando|envio) (?:un|una|el|la|tu) (?:evento|alarma|recordatorio|mensaje|cita)|""" +
            """(?:alarma|recordatorio|evento|mensaje) (?:puesto|puesta|creado|creada|enviado|cancelado|borrado)|""" +
            """(?:ahora|enseguida|ya) (?:te |le |lo |la )?(?:llamo|mando|envio|pongo|abro|aviso|apunto|quito|borro)|(?<!que )(?:le|les) (?:pregunto|escribo|digo|mando|envio|aviso)|te (?:aviso|avisare|recordare|despertare)|""" +
            """(?:le|les) (?:enviare|mandare|escribire|avisare|dire)|i(?: have|'ve)? (?:set|created|sent|cancelled|canceled|deleted|removed|added|scheduled|opened)|""" +
            """(?:alarm|reminder|event|message) (?:set|created|sent|cancelled|deleted))\b""",
    )

    fun of(reply: String): Boolean = CLAIM.containsMatchIn(fold(reply))

    fun correction(spanish: Boolean) =
        if (spanish) {
            "No he hecho nada en el móvil: no he entendido qué querías. Dímelo de otra forma."
        } else {
            "I haven't done anything on the phone: I didn't get what you wanted. Say it another way."
        }

    private fun fold(text: String) =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
}

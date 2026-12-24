package dev.localassistant.voice

import dev.localassistant.voice.ConversationGate.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationGateTest {
    private val later = 60_000L

    private fun judge(text: String, sinceReply: Long) =
        ConversationGate("es").apply { turnEnded(0) }.judge(text, sinceReply)

    @Test
    fun `background talk is ignored`() {
        val heard = listOf(
            "Get lost", "Barlen Tasto", "Um the", "Eh", "I'm not going to be there with you",
            "uno de estos en la cocina, otro en el salón y ahora también en la terraza",
            "La salsa se reparte por encima de la masa y el queso siempre al final.",
        )
        for (text in heard) assertEquals(text, Verdict.IGNORE, judge(text, later))
        val narrator = "La subida empieza en el refugio y durante las dos primeras horas el sendero va siempre por el bosque, y lo " +
            "bonito es llegar arriba cuando todavía no ha salido el sol, con las nubes por debajo y el valle entero en silencio, " +
            "porque luego sube la gente y ya no es lo mismo"
        assertEquals(Verdict.IGNORE, judge(narrator, 1_000))
        assertEquals(Verdict.IGNORE, judge("Get lost, and that was the end of it", 1_000))
    }

    @Test
    fun `questions and orders are taken at any time`() {
        val heard = listOf(
            "¿Qué hora es?", "pon una alarma a las 7", "oye", "cuéntame un chiste", "quién inventó la imprenta",
            "dile a Ana que llego tarde", "¿y el lunes?", "qué tiempo hace mañana",
        )
        for (text in heard) assertEquals(text, Verdict.ACCEPT, judge(text, later))
    }

    @Test
    fun `right after a reply a short answer is enough`() {
        for (text in listOf("El once", "mañana a las cinco", "sí", "no, el del fontanero", "vale, el segundo")) {
            assertEquals(text, Verdict.ACCEPT, judge(text, 3_000))
        }
        assertEquals(Verdict.IGNORE, judge("El once", later))
    }

    @Test
    fun `nothing but noise closes the conversation`() {
        val gate = ConversationGate("es").apply { turnEnded(0) }
        assertEquals(Verdict.IGNORE, gate.judge("Get lost", later))
        assertEquals(Verdict.IGNORE, gate.judge("Barlen Tasto", later))
        assertEquals(Verdict.CLOSE, gate.judge("Um the", later))
        val used = ConversationGate("es").apply { turnEnded(0) }
        used.judge("Get lost", later)
        used.judge("¿Qué hora es?", later)
        assertEquals(Verdict.IGNORE, used.judge("Get lost", later))
    }
}

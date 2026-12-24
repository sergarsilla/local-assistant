package dev.localassistant.llm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FalseClaimTest {
    @Test
    fun `claims of having done something`() {
        listOf(
            "He cancelado el evento y he puesto una alarma para las ocho.",
            "Listo, ya le mandé el mensaje a Ana por WhatsApp.",
            "Creo un evento para mañana a las 17:30 con el título de dentista.",
            "He pregunté en el grupo de primos a qué hora venís.",
            "I've set an alarm for 7.",
            "Le pregunto al grupo dónde estáis.",
            "Entendido, te aviso cuando ella te llame.",
        ).forEach { assertTrue(it, FalseClaim.of(it)) }
    }

    @Test
    fun `answers that do not claim an action`() {
        listOf(
            "El once de noviembre de 2026 fue un miércoles.",
            "No puedo ver tus recordatorios.",
            "El ajedrez se juega en un tablero de sesenta y cuatro casillas.",
            "¿Quieres que te cree un evento en el calendario?",
            "Hola, ¿en qué te puedo ayudar?",
        ).forEach { assertFalse(it, FalseClaim.of(it)) }
    }
}

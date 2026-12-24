package dev.localassistant.commands

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderTest {
    private val router = CommandRouter()

    // A Monday morning.
    private val now = LocalDateTime.of(2026, 12, 7, 11, 14)

    private fun reminder(text: String, spanish: Boolean = true): Triple<String, String, String> {
        val command = router.match(text, spanish, now)
        assertTrue("expected a reminder for '$text', got $command", command is Command.Action)
        command as Command.Action
        assertEquals("create_calendar_event", command.tool)
        return Triple(command.arguments["date"] as String, command.arguments["time"] as String, command.arguments["title"] as String)
    }

    @Test
    fun `a day of a month in words or digits`() {
        assertEquals(
            Triple("2026-12-19", "09:00", "Cancelar la cuenta de demo.example.c"),
            reminder("Ponme un recordatorio el diecinueve de diciembre de cancelar la cuenta de demo.example.c."),
        )
        assertEquals(Triple("2026-12-19", "09:00", "Ir al médico"), reminder("recuérdame el 19 de diciembre ir al médico"))
        assertEquals(
            Triple("2026-12-19", "09:30", "Ir al médico"),
            reminder("recuérdame el 19 de diciembre a las nueve y media de la mañana ir al médico"),
        )
    }

    @Test
    fun `a date already past this year is next year`() {
        assertEquals(Triple("2027-01-03", "09:00", "Pagar el seguro"), reminder("ponme un recordatorio el 3 de enero para pagar el seguro"))
        assertEquals("2027-01-02", reminder("recuérdame el día 2 comprar pan").first)
        assertEquals("2026-12-20", reminder("recuérdame el 20 comprar pan").first)
    }

    @Test
    fun `relative days and weekdays`() {
        assertEquals(Triple("2026-12-08", "17:00", "Llamar a Ana"), reminder("recuérdame mañana a las 5 llamar a Ana"))
        assertEquals(Triple("2026-12-11", "09:00", "Llamar al dentista"), reminder("recuérdame llamar al dentista el viernes"))
        assertEquals(Triple("2026-12-09", "09:00", "Revisar el coche"), reminder("recuérdame pasado mañana revisar el coche"))
        assertEquals(Triple("2026-12-08", "17:00", "Tengo dentista"), reminder("recuérdame que mañana por la tarde tengo dentista"))
        assertEquals("2026-12-14", reminder("recuérdame el lunes pagar el alquiler").first)
    }

    @Test
    fun `a time alone is the next time the clock shows it`() {
        assertEquals(Triple("2026-12-07", "20:00", "Sacar la basura"), reminder("recuérdame a las 8 de la tarde sacar la basura"))
        assertEquals(Triple("2026-12-08", "09:00", "Tomar la pastilla"), reminder("recuérdame a las 9 de la mañana tomar la pastilla"))
    }

    @Test
    fun `english reminders`() {
        assertEquals(
            Triple("2026-12-19", "09:00", "Cancel the account"),
            reminder("remind me on December 19 to cancel the account", spanish = false),
        )
        assertEquals("2026-12-08", reminder("remind me tomorrow at 6 pm to call mum", spanish = false).first)
    }

    @Test
    fun `events and appointments on a day`() {
        assertEquals(
            Triple("2026-12-11", "10:00", "Reunión con el banco"),
            reminder("crea un evento el viernes a las 10 reunión con el banco"),
        )
        assertEquals(Triple("2026-12-08", "17:30", "Cita con el dentista"), reminder("ponme una cita con el dentista mañana a las 5 y media"))
    }

    @Test
    fun `alarms for tomorrow ring in the morning and later ones become reminders`() {
        val tomorrow = router.match("ponme una alarma para mañana a las 7", true, now) as Command.Action
        assertEquals("set_alarm", tomorrow.tool)
        assertEquals(7, tomorrow.arguments["hour"])
        val tonight = router.match("pon una alarma a las 7", true, now) as Command.Action
        assertEquals(19, tonight.arguments["hour"])
        val friday = router.match("pon una alarma el viernes a las 8", true, now) as Command.Action
        assertEquals("create_calendar_event", friday.tool)
        assertEquals("2026-12-11", friday.arguments["date"])
        assertEquals("08:00", friday.arguments["time"])
    }

    @Test
    fun `a reminder without a day or time asks for one`() {
        assertTrue(router.match("recuérdame comprar pan", true, now) is Command.Answer)
    }

    @Test
    fun `phrasings heard from speech`() {
        assertEquals(
            Triple("2026-12-08", "17:30", "Dentista"),
            reminder("Ponemos un recordatorio mañana a las cinco y media de la tarde, eh, de dentista."),
        )
        val reply = router.match("Contesta a mi hermano que ok en Wasap", true, now) as Command.Action
        assertEquals("send_message", reply.tool)
        assertEquals("mi hermano", reply.arguments["recipient"])
        assertEquals("Ok", reply.arguments["text"])
        assertEquals("whatsapp", reply.arguments["app"])
    }

    @Test
    fun `weekday of a date comes from the calendar`() {
        assertEquals(Command.Answer("El 11 de noviembre de 2026 fue miércoles."), router.match("qué día de la semana fue el 11 de noviembre", true, now))
        assertEquals(
            Command.Answer("El 25 de diciembre de 2026 será viernes."),
            router.match("¿qué día cae el veinticinco de diciembre?", true, now),
        )
    }

    @Test
    fun `removing a reminder or alarm is refused, never turned into a new one`() {
        assertTrue(router.match("quita el recordatorio del fontanero y ponme una alarma", true, now) is Command.Answer)
        assertTrue(router.match("borra la alarma de las 7", true, now) is Command.Answer)
    }

    @Test
    fun `not reminders`() {
        val inMinutes = router.match("recuérdame en 10 minutos sacar la ropa", true, now) as Command.Action
        assertEquals("set_timer", inMinutes.tool)
        assertNotEquals("create_calendar_event", (router.match("¿qué recordatorios tengo?", true, now) as? Command.Action)?.tool)
        assertEquals("set_alarm", (router.match("pon una alarma a las 7", true, now) as Command.Action).tool)
    }
}

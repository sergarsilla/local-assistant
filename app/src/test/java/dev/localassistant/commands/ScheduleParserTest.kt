package dev.localassistant.commands

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleParserTest {
    private val router = CommandRouter()

    // A Wednesday evening.
    private val now = LocalDateTime.of(2026, 12, 23, 20, 30)

    private fun match(text: String, at: LocalDateTime = now) = router.match(text, spanish = true, now = at)

    private fun draft(text: String): Draft {
        val command = match(text)
        assertTrue("'$text' gave $command", command is Command.Schedule)
        return (command as Command.Schedule).draft
    }

    private fun check(text: String, kind: EntryKind, at: String, title: String?) {
        val draft = draft(text)
        assertEquals(text, kind, draft.kind)
        assertEquals(text, When.At(LocalDateTime.parse(at)), draft.moment)
        assertEquals(text, title, draft.title)
    }

    @Test
    fun `a reminder however it is asked for`() {
        val buyBread = listOf(
            "recuérdame mañana a las 10 comprar pan",
            "mañana a las 10 recuérdame comprar pan",
            "me puedes recordar mañana a las 10 comprar pan",
            "puedes recordarme mañana a las 10 comprar pan",
            "ponme un recordatorio para comprar pan mañana a las 10",
            "ponme un recordatorio para mañana a las 10 de comprar pan",
            "que no se me olvide mañana a las 10 comprar pan",
            "acuérdame mañana a las 10 de comprar pan",
            "Quiero un recordatorio mañana a las diez para comprar pan, por favor.",
            "avísame mañana a las 10 de comprar pan",
            "Ponemos un recordatorio mañana a las diez de la mañana, eh, de comprar pan.",
        )
        for (text in buyBread) check(text, EntryKind.REMINDER, "2026-12-24T10:00", "Comprar pan")
        check("remind me tomorrow at 10 to buy bread", EntryKind.REMINDER, "2026-12-24T10:00", "Buy bread")
    }

    @Test
    fun `the evening is not the morning`() {
        check("recuérdame hoy a las 9 sacar la basura", EntryKind.REMINDER, "2026-12-23T21:00", "Sacar la basura")
        check("recuérdame esta noche sacar la basura", EntryKind.REMINDER, "2026-12-23T21:00", "Sacar la basura")
        check("recuérdame el viernes a la una y media comer con Ana", EntryKind.REMINDER, "2026-12-25T13:30", "Comer con Ana")
    }

    @Test
    fun `what the reminder is about keeps its own words`() {
        check("recuérdame mañana cancelar la cita del viernes", EntryKind.REMINDER, "2026-12-24T09:00", "Cancelar la cita del viernes")
        check("recuérdame el 25 a las 12 comprar tres regalos", EntryKind.REMINDER, "2026-12-25T12:00", "Comprar tres regalos")
        check("recuérdame mañana comprar dos barras de pan a las 11", EntryKind.REMINDER, "2026-12-24T11:00", "Comprar dos barras de pan")
        assertEquals("Cancelar la cita del viernes", draft("recuérdame cancelar la cita del viernes").title)
        assertEquals(null, draft("recuérdame cancelar la cita del viernes").moment)
        check(
            "Ponme un recordatorio a las cuatro y media de que tengo que pasar a recoger el paquete del vecino.",
            EntryKind.REMINDER, "2026-12-24T16:30", "Tengo que pasar a recoger el paquete del vecino",
        )
    }

    @Test
    fun `events and appointments`() {
        check("ponme una cita con el dentista mañana a las 5 y media", EntryKind.EVENT, "2026-12-24T17:30", "Cita con el dentista")
        check("apunta dentista el viernes a las 10", EntryKind.EVENT, "2026-12-25T10:00", "Dentista")
        check("apúntame que mañana a las 10 tengo dentista", EntryKind.EVENT, "2026-12-24T10:00", "Tengo dentista")
        check("añade al calendario dentista el viernes a las 10", EntryKind.EVENT, "2026-12-25T10:00", "Dentista")
        check("mete en el calendario cena con Ana el sábado a las 9 de la noche", EntryKind.EVENT, "2026-12-26T21:00", "Cena con Ana")
        check("tengo cita con el dentista el viernes a las 10, apúntalo", EntryKind.EVENT, "2026-12-25T10:00", "Cita con el dentista")
        check("crea un evento el viernes a las 10 reunión con el banco", EntryKind.EVENT, "2026-12-25T10:00", "Reunión con el banco")
    }

    @Test
    fun `alarms`() {
        check("pon una alarma a las 7", EntryKind.ALARM, "2026-12-24T07:00", null)
        check("despiértame mañana a las 8", EntryKind.ALARM, "2026-12-24T08:00", null)
        check("ponme una alarma a la una", EntryKind.ALARM, "2026-12-24T01:00", null)
        check("ponme la alarma para las siete y media", EntryKind.ALARM, "2026-12-24T07:30", null)
        check("pon una alarma a las 7 para ver las noticias", EntryKind.ALARM, "2026-12-24T07:00", "Ver las noticias")
        assertEquals(When.In(1200), draft("pon una alarma en 20 minutos").moment)
        assertEquals(When.In(1800), draft("ponme una alarma para dentro de media hora").moment)
        val workdays = DayOfWeek.entries.take(5).toSet()
        assertEquals(When.Repeating(workdays, LocalTime.of(7, 0)), draft("pon una alarma de lunes a viernes a las 7").moment)
        assertEquals(Draft.Gap.TIME, draft("ponme una alarma").gap)
        assertEquals(Draft.Gap.TIME, draft("ponme la alarma mañana por la mañana").gap)
    }

    @Test
    fun `timers`() {
        for ((text, seconds) in mapOf("pon 10 minutos" to 600, "temporizador 10 minutos" to 600, "ponme 5 minutos en el temporizador" to 300, "cuenta 10 minutos" to 600)) {
            assertEquals(text, EntryKind.TIMER, draft(text).kind)
            assertEquals(text, When.In(seconds), draft(text).moment)
        }
        assertEquals(Draft.Gap.TIME, draft("pon un temporizador").gap)
        val oven = draft("recuérdame dentro de 20 minutos apagar el horno")
        assertEquals(When.In(1200) to "Apagar el horno", oven.moment to oven.title)
    }

    @Test
    fun `talk about alarms never sets one`() {
        val said = listOf(
            "no me pongas una alarma a las 7", "no pongas ninguna alarma", "el otro día puse una alarma a las 7 y no sonó",
            "si pongo una alarma a las 7 cuánto duermo", "Si pongo la alarma a las 7, ¿cuántas horas duermo?",
            "¿Cómo funciona una alarma de incendios?", "¿Qué es un temporizador?", "Is my alarm set for 7?", "Did I set an alarm for 7?",
            "Mi temporizador de 10 minutos no suena", "ayer vino el fontanero a las siete y no estaba", "How does a timer work?",
            "la alarma de las 7 no ha sonado", "el recordatorio de ayer no salió",
        )
        for (text in said) assertTrue("$text -> ${match(text)}", match(text) !is Command.Schedule && match(text) !is Command.Delete)
    }

    @Test
    fun `removing and moving name what they mean`() {
        assertEquals(Command.Delete(Target(EntryKind.ALARM, "de las 7")), match("Quita la alarma de las 7"))
        assertEquals(Command.Delete(Target(EntryKind.REMINDER, "del fontanero")), match("borra el recordatorio del fontanero"))
        assertEquals(Command.Delete(Target(EntryKind.EVENT, "del viernes")), match("borra el evento del viernes"))
        assertEquals(Command.Delete(Target(null, "", last = true)), match("quítalo"))
        assertEquals(Command.Move(Target(EntryKind.ALARM, "de las 7"), "las 8"), match("cambia la alarma de las 7 a las 8"))
        assertEquals(Command.Move(Target(EntryKind.REMINDER, "del fontanero"), "las cinco"), match("cambia el recordatorio del fontanero a las cinco"))
        assertEquals(Command.Move(Target(EntryKind.EVENT, "del dentista"), "viernes"), match("mueve la cita del dentista al viernes"))
        assertEquals(Command.Move(Target(null, "", last = true), "las 6"), match("cámbialo a las 6"))
        assertNull(match("cancela la suscripción"))
    }

    @Test
    fun `asking what is set`() {
        assertEquals(EntryKind.ALARM, (match("¿Qué alarmas tengo?") as Command.ListEntries).kind)
        assertEquals(EntryKind.REMINDER, (match("dime los recordatorios que tengo mañana") as Command.ListEntries).kind)
        assertEquals("manana", (match("¿Qué tengo mañana?") as Command.ListEntries).dayWords)
        assertTrue(match("¿Tengo alarma a las 7?") is Command.ListEntries)
    }

    @Test
    fun `two orders are taken one at a time`() {
        val command = match("quita el recordatorio del fontanero y ponme una alarma") as Command.OneAtATime
        assertEquals(Command.Delete(Target(EntryKind.REMINDER, "del fontanero")), command.first)
        assertEquals("ponme una alarma", command.left)
        assertEquals(Command.Schedule(Draft(EntryKind.REMINDER, "Comprar pan y leche", When.At(LocalDateTime.parse("2026-12-24T09:00")), "manana")), match("recuérdame mañana comprar pan y leche"))
    }

    @Test
    fun `the next words fill what was missing`() {
        val bread = draft("recuérdame comprar pan")
        assertEquals(Draft.Gap.DAY, bread.gap)
        val filled = bread.answeredWith("mañana a las 5", now)!!
        assertEquals(When.At(LocalDateTime.parse("2026-12-24T17:00")), filled.moment)
        assertEquals("Comprar pan", filled.title)

        val alarm = draft("ponme la alarma mañana")
        assertEquals(When.At(LocalDateTime.parse("2026-12-24T07:00")), alarm.answeredWith("a las siete", now)!!.moment)
        assertEquals(When.At(LocalDateTime.parse("2026-12-24T07:00")), alarm.answeredWith("las 7", now)!!.moment)

        val untitled = draft("Pon un recordatorio el treinta de diciembre.")
        assertEquals(Draft.Gap.TITLE, untitled.gap)
        assertEquals("Cancelar la cuenta", untitled.answeredWith("para cancelar la cuenta", now)!!.title)

        assertNull(bread.answeredWith("¿quién ganó el partido de ayer por la noche?", now))
        assertNull(bread.answeredWith("cuéntame un chiste", now))
    }

    @Test
    fun `a move keeps what was not said`() {
        val from = LocalDateTime.of(2026, 12, 28, 16, 30)
        fun moved(words: String) = WhenParser.moved(words, from, now, WhenParser.Style.REMINDER)
        assertEquals(When.At(LocalDateTime.of(2026, 12, 28, 17, 0)), moved("las cinco"))
        assertEquals(When.At(LocalDateTime.of(2026, 12, 25, 16, 30)), moved("viernes"))
        assertEquals(When.At(LocalDateTime.of(2026, 12, 24, 10, 0)), moved("manana a las 10"))
    }
}

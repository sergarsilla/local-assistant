package dev.localassistant.commands

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each phrase means to a person, whatever the wording: written before the parser. */
class WhenParserTest {
    // A Wednesday evening, when most of the wrong dates used to happen.
    private val evening = LocalDateTime.of(2026, 12, 23, 20, 30)
    private val morning = LocalDateTime.of(2026, 12, 23, 10, 0)

    private fun read(text: String, now: LocalDateTime = evening, alarm: Boolean = false) =
        WhenParser.parse(SpokenText.fold(text), now, if (alarm) WhenParser.Style.ALARM else WhenParser.Style.REMINDER).moment

    private fun check(expected: String, text: String, now: LocalDateTime = evening, alarm: Boolean = false) =
        assertEquals("$text (now $now)", When.At(LocalDateTime.parse(expected)), read(text, now, alarm))

    @Test
    fun `today is never in the past`() {
        check("2026-12-23T21:00", "hoy a las 9")
        check("2026-12-23T22:00", "esta noche a las 10")
        check("2026-12-23T21:00", "esta noche")
        check("2026-12-23T22:00", "hoy a las 10 de la noche")
        check("2026-12-23T22:00", "a las 10")
        check("2026-12-24T01:00", "esta noche a la una")
        check("2026-12-23T17:00", "esta tarde", morning)
        check("2026-12-23T17:00", "hoy a las cinco", morning)
        check("2026-12-23T11:00", "hoy a las 11", morning)
    }

    @Test
    fun `a time gone by today is reported, not saved`() {
        assertEquals(When.Past, read("hoy a las 9 de la mañana"))
        assertEquals(When.Past, read("esta tarde a las 5"))
        assertEquals(When.Past, read("hoy a las 9", LocalDateTime.of(2026, 12, 23, 22, 0)))
        assertEquals(When.Past, read("el 3 de marzo de 2020"))
    }

    @Test
    fun `a day without a time needs one only when the usual hour has gone`() {
        check("2026-12-24T09:00", "mañana")
        check("2026-12-24T17:00", "mañana por la tarde")
        check("2026-12-24T21:00", "mañana por la noche")
        check("2026-12-24T09:00", "mañana por la mañana")
        assertTrue(read("hoy") is When.Unclear)
    }

    @Test
    fun `one o'clock is a time like any other`() {
        check("2026-12-25T13:30", "el viernes a la una y media")
        check("2026-12-24T13:00", "mañana a la una")
        check("2026-12-24T01:15", "a la una y cuarto", alarm = true)
        check("2026-12-24T13:00", "mañana at one")
    }

    @Test
    fun `noon and midnight`() {
        check("2026-12-24T12:00", "mañana a mediodía")
        check("2026-12-24T12:00", "mañana al mediodía")
        check("2026-12-24T00:00", "a medianoche")
        check("2026-12-24T00:00", "a las 12 de la noche")
        check("2026-12-24T12:00", "mañana a las 12 de la mañana")
    }

    @Test
    fun `minutes said in every way`() {
        check("2026-12-24T17:30", "mañana a las cinco y media")
        check("2026-12-24T17:30", "mañana a las 17:30")
        check("2026-12-24T17:30", "mañana a las cinco treinta")
        check("2026-12-24T10:45", "mañana a las once menos cuarto")
        check("2026-12-24T10:35", "mañana a las once menos veinticinco")
        check("2026-12-24T10:20", "mañana a las 10 y veinte")
        check("2026-12-24T10:35", "mañana a las diez y treinta y cinco")
        check("2026-12-24T18:05", "mañana a las 6 y cinco de la tarde")
        check("2026-12-24T18:45", "tomorrow at 6:45 pm")
    }

    @Test
    fun `days counted from now`() {
        check("2026-12-25T09:00", "en dos días")
        check("2026-12-26T09:00", "dentro de 3 días")
        check("2026-12-26T10:00", "dentro de tres días a las 10")
        check("2026-12-30T09:00", "dentro de una semana")
        check("2026-12-28T09:00", "la semana que viene")
        check("2026-12-25T09:00", "pasado mañana")
        check("2026-12-25T09:00", "in two days")
    }

    @Test
    fun `named days`() {
        check("2026-12-25T10:00", "el viernes a las 10")
        check("2026-12-28T09:00", "el lunes que viene")
        check("2026-12-30T09:00", "el miércoles")
        check("2027-01-02T09:00", "el 2 de enero")
        check("2026-12-31T09:00", "el 31")
        check("2027-01-05T09:00", "el día 5")
        check("2027-12-19T09:00", "el diecinueve de diciembre")
        check("2026-12-26T21:00", "el sábado a las 9 de la noche")
        // February has no 30th: the next month that has one.
        check("2027-03-30T09:00", "el 30", LocalDateTime.of(2027, 2, 1, 10, 0))
    }

    @Test
    fun `lengths of time`() {
        assertEquals(When.In(1200), read("en 20 minutos"))
        assertEquals(When.In(1200), read("dentro de veinte minutos"))
        assertEquals(When.In(3600), read("en una hora"))
        assertEquals(When.In(5400), read("dentro de una hora y media"))
        assertEquals(When.In(1800), read("para dentro de media hora"))
        assertEquals(When.In(900), read("en un cuarto de hora"))
        assertEquals(When.In(4800), read("en 1 hora y 20 minutos"))
        assertEquals(When.In(600), read("in ten minutes"))
        assertEquals(When.In(600), read("cuando pasen 10 minutos"))
    }

    @Test
    fun `repetition is kept, not flattened to one day`() {
        val week = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        assertEquals(When.Repeating(DayOfWeek.entries.toSet(), LocalTime.of(9, 0)), read("todos los días a las 9"))
        assertEquals(When.Repeating(week, LocalTime.of(7, 0)), read("de lunes a viernes a las 7", alarm = true))
        assertEquals(When.Repeating(week, LocalTime.of(7, 0)), read("entre semana a las 7", alarm = true))
        assertEquals(When.Repeating(setOf(DayOfWeek.MONDAY), LocalTime.of(9, 0)), read("cada lunes"))
        assertEquals(When.Repeating(setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY), LocalTime.of(19, 0)), read("los lunes y jueves a las 7 de la tarde"))
        assertTrue(read("cada mes") is When.Unclear)
        assertTrue(read("cada 8 horas") is When.Unclear)
    }

    @Test
    fun `alarms take the next time the clock shows it`() {
        check("2026-12-24T07:00", "a las 7", alarm = true)
        check("2026-12-23T19:00", "a las 7", morning, alarm = true)
        check("2026-12-24T05:00", "mañana a las 5", alarm = true)
        check("2026-12-24T06:55", "a las 7 menos 5", alarm = true)
    }

    @Test
    fun `nothing said is not a time`() {
        assertEquals(null, read("comprar pan"))
        assertEquals(null, read("comprar dos barras de pan"))
        assertEquals(null, read("cancelar la cita del viernes"))
    }

    @Test
    fun `an hour that does not exist is asked about`() {
        assertTrue(read("mañana a las 27") is When.Unclear)
        assertTrue(read("el 32 de enero") is When.Unclear)
    }
}

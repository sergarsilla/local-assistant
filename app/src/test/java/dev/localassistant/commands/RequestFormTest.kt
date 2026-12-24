package dev.localassistant.commands

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RequestFormTest {
    private val now = LocalDateTime.of(2026, 12, 23, 20, 30)

    private fun read(said: String, intent: String, who: String = "", what: String = "", whenWords: String = "") =
        RequestForm.read("""{"intent":"$intent","who":"$who","what":"$what","when":"$whenWords"}""", said, true, now)

    @Test
    fun `whatever the model reads is confirmed first`() {
        val reminder = read("necesito que mañana me avises a las once para lo del banco", "reminder", what = "avises para lo del banco", whenWords = "mañana a las once") as Command.Schedule
        assertTrue(reminder.confirm)
        assertEquals("Lo del banco" to When.At(LocalDateTime.of(2026, 12, 24, 11, 0)), reminder.draft.title to reminder.draft.moment)
        for (command in listOf(
            read("sácame la calculadora que tengo cuentas", "open", what = "calculadora"),
            read("quiero hablar por teléfono con Ana", "call", who = "Ana"),
            read("avisa a Ana de que llego tarde", "message", who = "Ana", what = "Llego tarde"),
            read("quiero ir a Toledo, ponme la ruta", "navigate", what = "Toledo"),
        )) assertTrue("$command", (command as Command.Action).question != null)
    }

    @Test
    fun `an alarm does not keep the asking as its name`() {
        val alarm = read("me gustaría que me despertaras a las seis y cuarto de la mañana", "alarm", what = "me despertaras a las seis y cuarto de la mañana", whenWords = "a las seis y cuarto de la mañana") as Command.Schedule
        assertEquals(null, alarm.draft.title)
        assertEquals(When.At(LocalDateTime.of(2026, 12, 24, 6, 15)), alarm.draft.moment)
    }

    @Test
    fun `words nobody said are not an order`() {
        assertNull(read("avisa a mi hermana", "message", who = "Roberto", what = "Hola"))
        assertNull(read("ponme eso para luego", "reminder", what = "comprar entradas"))
        assertNull(read("recuérdame lo del banco", "reminder", what = "lo del banco", whenWords = "mañana"))
        val cut = read("necesito que mañana me avises a las once del banco", "reminder", what = "banco", whenWords = "mañana") as Command.Schedule
        assertEquals(When.At(LocalDateTime.of(2026, 12, 24, 11, 0)), cut.draft.moment)
        assertNull(read("abre eso", "chat"))
        assertNull(RequestForm.read("not json", "abre eso", true, now))
    }

    @Test
    fun `removing is never read as changing`() {
        assertEquals(Command.Delete(Target(EntryKind.ALARM, "de las 7")), read("quítame de en medio la alarma de las 7", "change", what = "la alarma de las 7").let { command ->
            (command as Command.Delete).copy(target = command.target.copy(words = command.target.words.removePrefix("la").trim()))
        })
    }

    @Test
    fun `a question for someone is sent as one`() {
        val asked = read("pregúntale a Ana si viene mañana", "message", who = "Ana", what = "si viene mañana") as Command.Action
        assertEquals("¿Viene mañana?", asked.arguments["text"])
    }

    @Test
    fun `only what could be an order is worth a look`() {
        for (text in listOf("quiero hablar por teléfono con Ana, llámala", "avisa a Ana", "acuérdate de decirme lo del banco mañana")) assertTrue(text, RequestForm.worthFilling(text))
        for (text in listOf("¿quién ganó el partido?", "cuéntame un chiste", "no me avises", "si pongo una alarma a las 7 cuánto duermo", "ayer vino el fontanero", "Get lost")) {
            assertFalse(text, RequestForm.worthFilling(text))
        }
    }

    @Test
    fun `yes and no to a card`() {
        for (text in listOf("Sí.", "vale", "sí, hazlo", "See.", "venga, dale", "confirmar")) assertTrue(text, Consent.isYes(text))
        for (text in listOf("no", "No, déjalo.", "cancela", "nada, gracias")) assertTrue(text, Consent.isNo(text))
        for (text in listOf("sí, pero a las seis", "no sé qué hora es", "vale y qué tiempo hace")) assertFalse(text, Consent.isYes(text) || Consent.isNo(text))
    }
}

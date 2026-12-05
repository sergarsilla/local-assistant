package dev.localassistant.assistant

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenContextTest {
    @Test
    fun `questions about the screen are recognised in both languages`() {
        listOf("resúmelo", "¿qué pone en la pantalla?", "tradúceme el mensaje", "summarize this page", "what does this say", "¿qué es esto?", "lee esto")
            .forEach { assertTrue(it, ScreenContext.mentionsScreen(it)) }
    }

    @Test
    fun `other questions are not`() {
        listOf("pon una alarma a las 7", "set a timer for 5 minutes", "¿qué tiempo hará mañana?",
            "Vale, esto por si se me olvida luego", "lo que dice mi madre", "lo que hay que hacer")
            .forEach { assertFalse(it, ScreenContext.mentionsScreen(it)) }
    }
}

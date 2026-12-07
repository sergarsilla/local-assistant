package dev.localassistant.llm

import org.junit.Assert.assertEquals
import org.junit.Test

class PlainNumbersTest {
    @Test
    fun `both formats become one`() {
        assertEquals("cuesta 48110.3 euros", PlainNumbers.of("cuesta 48.110,3 euros"))
        assertEquals("es el \$47948.44 USD", PlainNumbers.of("es el \$47,948.44 USD"))
        assertEquals("volumen de \$47378079271.17", PlainNumbers.of("volumen de \$47,378,079,271.17"))
        assertEquals("48068.79 US$, subida de 7.91 %", PlainNumbers.of("48.068,79 US$, subida de 7,91 %"))
        assertEquals("1500000 habitantes", PlainNumbers.of("1.500.000 habitantes"))
    }

    @Test
    fun `plain numbers, dates and versions stay`() {
        assertEquals("el 19/12/2026 a las 10:30, versión 2.1.3", PlainNumbers.of("el 19/12/2026 a las 10:30, versión 2.1.3"))
        assertEquals("48337.85 USD y 12 grados", PlainNumbers.of("48337.85 USD y 12 grados"))
    }
}

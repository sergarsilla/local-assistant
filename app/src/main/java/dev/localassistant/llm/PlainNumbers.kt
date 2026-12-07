package dev.localassistant.llm

/**
 * Rewrites numbers in one unambiguous form, without thousands separators and with a decimal
 * point: "$47,948.44" and "48.110,3" become "$47948.44" and "48110.3". Search results mix
 * English and Spanish formats, and the model read one as the other: a bitcoin at 48,000 dollars
 * came out as 470,000.
 */
internal object PlainNumbers {
    private val ENGLISH_GROUPED = Regex("""(?<![\d.,])\d{1,3}(?:,\d{3})+(?:\.\d+)?(?![\d,])""")
    private val SPANISH_GROUPED = Regex("""(?<![\d.,])\d{1,3}(?:\.\d{3})+(?:,\d+)?(?![\d.])""")
    private val DECIMAL_COMMA = Regex("""(?<![\d.,])(\d+),(\d{1,2})(?![\d,])""")

    fun of(text: String): String = text
        .replace(ENGLISH_GROUPED) { it.value.replace(",", "") }
        .replace(SPANISH_GROUPED) { it.value.replace(".", "").replace(',', '.') }
        .replace(DECIMAL_COMMA) { "${it.groupValues[1]}.${it.groupValues[2]}" }
}

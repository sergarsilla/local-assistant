package dev.localassistant.commands

/**
 * What was said, without the courtesy around it. [folded] lines up character by character
 * with the part of the original it came from, so names and places keep their own spelling.
 */
internal class Said private constructor(private val source: String, private val offset: Int, val folded: String) {
    val digits: String = SpokenText.digitize(folded)
    val text: String get() = original(folded.indices)

    fun original(range: IntRange) = source.substring(offset + range.first, offset + range.last + 1).trim()

    /** The original words at the folded positions marked in [keep], gaps closed with a space. */
    fun kept(keep: BooleanArray): String = buildString {
        var gap = false
        for (i in keep.indices) {
            if (keep[i]) {
                if (gap && isNotEmpty()) append(' ')
                append(source[offset + i])
                gap = false
            } else {
                gap = true
            }
        }
    }

    companion object {
        fun of(utterance: String): Said? {
            val folded = SpokenText.fold(utterance)
            val start = LEADING.find(folded)?.range?.last?.plus(1) ?: 0
            val end = TRAILING.find(folded, start)?.range?.first ?: folded.length
            if (end <= start) return null
            return Said(utterance, start, folded.substring(start, end))
        }

        private val LEADING = Regex(
            """^(?:[\s¿¡"']|(?:oye|hey|ok|okay|vale|venga|ay|pues|bueno|a ver|eh|mira|anda|entonces|hola|buenas|hello|hi|tio|bro|""" +
                """por favor|porfa|please|si(?=,)|yes(?=,)|""" +
                """(?:me )?puedes|(?:me )?podrias|can you|could you|quiero que|necesito que)[,\s]+)*""",
        )
        private val TRAILING = Regex("""(?:[\s,]+(?:por favor|porfa|please|gracias|thanks|thank you))*[\s?!.]*$""")
    }
}

package dev.localassistant.voice

import dev.localassistant.commands.RequestForm
import dev.localassistant.commands.SpokenText

/**
 * Decides whether something heard in conversation mode was said to the assistant. The microphone
 * is open the whole time, so a television or someone else in the room is heard just as well.
 * Straight after a reply nearly anything may be the answer to it; later on it has to sound like
 * a question, an order or a call. When only noise comes in, the conversation closes itself.
 */
class ConversationGate(private val language: String) {
    enum class Verdict { ACCEPT, IGNORE, CLOSE }

    private var ignored = 0
    private var lastTurnEnd = Long.MIN_VALUE

    /** The assistant stopped talking, or has just opened: what comes next is probably for it. */
    fun turnEnded(atMillis: Long) {
        lastTurnEnd = atMillis
    }

    /** [startedAtMillis] is when the words began, not when they had been transcribed. */
    fun judge(text: String, startedAtMillis: Long): Verdict {
        val justAfterReply = lastTurnEnd != Long.MIN_VALUE && startedAtMillis - lastTurnEnd <= FOLLOW_UP_MS
        if (isForAssistant(text, justAfterReply)) {
            ignored = 0
            return Verdict.ACCEPT
        }
        ignored++
        return if (ignored >= MAX_IGNORED) Verdict.CLOSE else Verdict.IGNORE
    }

    private fun isForAssistant(text: String, justAfterReply: Boolean): Boolean {
        val folded = SpokenText.fold(text).trim(' ', '.', ',', '!', '?', '¿', '¡')
        val words = folded.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || words.all { it in HESITATIONS }) return false
        // Nobody dictates a paragraph to an assistant; narrators do little else.
        if (words.size > MAX_WORDS) return false
        if (CALLS.containsMatchIn(folded)) return true
        val otherLanguage = LanguageGuess.of(text)?.let { it != language } == true
        if (otherLanguage) return false
        if ('?' in text || QUESTION.containsMatchIn(folded) || RequestForm.worthFilling(text)) return true
        return justAfterReply && words.size <= MAX_FOLLOW_UP_WORDS
    }

    private companion object {
        const val FOLLOW_UP_MS = 8_000L
        const val MAX_IGNORED = 3
        const val MAX_WORDS = 40
        const val MAX_FOLLOW_UP_WORDS = 20
        val HESITATIONS = setOf("eh", "em", "ehm", "mm", "mmm", "ah", "oh", "uh", "um", "jaja", "ja", "yeah", "hm", "hmm", "the", "a", "y")
        val CALLS = Regex("""^(?:oye|escucha|hola|hey|asistente|perdona|listen|hello|hi)\b""")
        val QUESTION = Regex(
            """^(?:y )?(?:que|quien|quienes|cual|cuales|cuando|donde|como|cuanto|cuanta|cuantos|cuantas|por que|a que|de que|en que|puedes|sabes|dime|""" +
                """explica(?:me)?|cuenta(?:me)?|busca(?:me)?|resume|traduce(?:me)?|hablame|recomienda(?:me)?|dame|""" +
                """what|who|which|when|where|how|why|can you|do you|tell me|explain|search|find|give me|translate)\b""",
        )
    }
}

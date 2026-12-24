package dev.localassistant.commands

/** What to ask when a draft is not complete, or before acting on one that was interpreted. */
internal object DraftQuestion {
    fun of(draft: Draft, gap: Draft.Gap, spanish: Boolean): String {
        val alarm = draft.kind == EntryKind.ALARM
        return when (gap) {
            Draft.Gap.TITLE -> when {
                draft.kind == EntryKind.EVENT -> if (spanish) "¿Qué apunto?" else "What should I write down?"
                else -> if (spanish) "¿Qué te recuerdo?" else "What should I remind you of?"
            }
            Draft.Gap.DAY -> if (spanish) "¿Para cuándo? Dime el día o la hora." else "When for? Tell me the day or the time."
            Draft.Gap.TIME -> when {
                draft.kind == EntryKind.TIMER -> if (spanish) "¿De cuánto tiempo?" else "For how long?"
                alarm -> if (spanish) "¿A qué hora pongo la alarma?" else "What time should the alarm ring?"
                else -> if (spanish) "¿A qué hora?" else "At what time?"
            }
            Draft.Gap.PAST -> if (spanish) "Esa hora ya ha pasado. ¿Para cuándo lo pongo?" else "That time has already gone by. When should it be?"
            Draft.Gap.IMPOSSIBLE -> if (spanish) "Esa fecha u hora no existe. ¿Para cuándo es?" else "That date or time does not exist. When is it?"
            Draft.Gap.REPETITION ->
                if (spanish) "Puedo repetirlo cada día o ciertos días de la semana, pero no así. ¿Qué días y a qué hora?"
                else "I can repeat it daily or on certain weekdays, but not like that. Which days, and what time?"
        }
    }

    fun confirm(draft: Draft, described: String, spanish: Boolean): String = when (draft.kind) {
        EntryKind.ALARM -> if (spanish) "¿Pongo esta alarma? $described." else "Set this alarm? $described."
        EntryKind.TIMER -> if (spanish) "¿Pongo este temporizador? $described." else "Start this timer? $described."
        EntryKind.REMINDER, EntryKind.EVENT -> if (spanish) "¿Apunto esto? $described." else "Write this down? $described."
    }
}

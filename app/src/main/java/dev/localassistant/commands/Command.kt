package dev.localassistant.commands

/** Something the user asked for, understood well enough for the app to do it itself. */
sealed interface Command {
    /** Run [tool] with [arguments] and, if it worked, say [confirmation]. */
    data class Action(
        val tool: String,
        val arguments: Map<String, Any>,
        val confirmation: String,
        /** The name as said, which the tool may resolve to a contact or an app by another name. */
        val subject: String? = null,
        /** Set when the words were interpreted rather than matched: shown on a card and done only once confirmed. */
        val question: String? = null,
    ) : Command

    /** The answer is already known. */
    data class Answer(val text: String) : Command

    /** Search the web for [query] and let the model answer from what comes back. */
    data class Lookup(val query: String) : Command

    /** Reads [app], first going to its [section] ("pedidos") when one was named. A null app is the messaging one. */
    data class Read(val app: String?, val section: String? = null) : Command

    /** Opens one of the pages the last search found, counting from zero. */
    data class OpenResult(val index: Int) : Command

    data class Fact(val fact: DeviceFact) : Command

    /** Sets something for later; [confirm] when the words were interpreted rather than matched. */
    data class Schedule(val draft: Draft, val confirm: Boolean = false) : Command

    data class Delete(val target: Target) : Command

    /** Moves [target] to the time in [newTime], folded words such as "mañana a las cinco". */
    data class Move(val target: Target, val newTime: String) : Command

    data class ListEntries(val kind: EntryKind?, val dayWords: String) : Command

    /** [first] now, and [left] still to be asked for: two orders at once are taken one at a time. */
    data class OneAtATime(val first: Command, val left: String) : Command
}

enum class DeviceFact { BATTERY, STORAGE }

enum class EntryKind { ALARM, TIMER, REMINDER, EVENT }

/** Which entry the user means: its [kind] when said, and folded [words] with its name, day or hour. */
data class Target(val kind: EntryKind?, val words: String, val last: Boolean = false)

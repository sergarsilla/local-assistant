package dev.localassistant.bench

import android.os.SystemClock
import dev.localassistant.AssistantRuntime
import dev.localassistant.llm.ChatSession

/**
 * Holds one conversation through the real session, a line per turn, and reports each reply and
 * card. A line reading `!confirm` or `!discard` answers the card, and `!new` starts over; nothing
 * is saved to the history. It acts on the phone for real: use made-up titles and chats only.
 */
class DialogueTest(private val report: (String) -> Unit) {

    fun run(lines: List<String>) {
        val tools = AssistantRuntime.tools
        val chat = ChatSession(AssistantRuntime.engine, AssistantRuntime.scope, tools, history = null)
        AssistantRuntime.engine.preload(ChatSession.FORM, chat::preface)
        for (line in lines) {
            val start = SystemClock.elapsedRealtime()
            when (line) {
                "!confirm" -> chat.confirmPending()
                "!discard" -> tools.discardPendingAction()
                "!new" -> chat.clear()
                else -> chat.send(line)
            }
            SystemClock.sleep(50)
            while (chat.generating.value && SystemClock.elapsedRealtime() - start < TURN_TIMEOUT_MS) SystemClock.sleep(20)
            val reply = chat.messages.value.lastOrNull()?.text?.replace('\n', ' ')
            report("SAY ${SystemClock.elapsedRealtime() - start}ms | $line | $reply | card=${tools.actions.pending.value?.let { "${it.kind} ${it.detail}" }} ${chat.error.value ?: ""}")
        }
        tools.discardPendingAction()
    }

    private companion object {
        const val TURN_TIMEOUT_MS = 60_000L
    }
}

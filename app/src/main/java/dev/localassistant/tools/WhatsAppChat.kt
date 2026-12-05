package dev.localassistant.tools

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.localassistant.screen.AppControl
import dev.localassistant.screen.AppReaderService
import dev.localassistant.screen.AppStep
import dev.localassistant.screen.StepOutcome

/**
 * Writes a message into a WhatsApp chat the way the user would, which reaches groups and people
 * missing from the contacts: open WhatsApp, find the chat by its name, type the text. Sending is
 * left for the user to confirm.
 */
class WhatsAppChat(private val context: Context, private val launcher: ActivityLauncher) {

    sealed interface Outcome {
        /** The text is in the chat's box; [send] presses Send once the user agrees. */
        data class Ready(val chat: String, val send: () -> Unit) : Outcome
        data class Failed(val why: String) : Outcome
    }

    val available: Boolean get() = AppReaderService.instance != null

    /** Must run with the panel out of the way, like any other in-app step. */
    fun prepare(chat: String, text: String): Outcome {
        val reader = AppReaderService.instance ?: return Outcome.Failed("using other apps is turned off")
        val control = AppControl(reader, context.packageName)
        val intent = context.packageManager.getLaunchIntentForPackage(WHATSAPP_PACKAGE)
            // Starts from the chat list whatever WhatsApp was showing last.
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ?: return Outcome.Failed("WhatsApp is not installed")
        runCatching { launcher.launch(intent, leavesPanel = false) }.onFailure { return Outcome.Failed("could not open WhatsApp") }
        poll(OPEN_TIMEOUT_MS) { control.topPackage()?.takeIf { it == WHATSAPP_PACKAGE } }
            ?: return Outcome.Failed("WhatsApp did not open")
        SystemClock.sleep(SETTLE_MS)

        val shown = control.labelOf(chat) ?: search(control, chat)
            ?: return Outcome.Failed("no WhatsApp chat is called \"$chat\"")
        if (control.run(AppStep.Tap(shown)) !is StepOutcome.Done) return Outcome.Failed("could not open the chat $shown")
        // A busy chat takes a while to draw its message box; setting the text again is harmless.
        poll(OPEN_TIMEOUT_MS) { control.run(AppStep.Type(text, null)) as? StepOutcome.Done }
            ?: return Outcome.Failed("could not write in the chat $shown")
        SystemClock.sleep(TYPE_SETTLE_MS)
        val sendLabel = SEND_LABELS.firstNotNullOfOrNull { control.labelOf(it) }
            ?: return Outcome.Failed("WhatsApp shows no Send button")
        return Outcome.Ready(shown) {
            val again = AppReaderService.instance?.let { AppControl(it, context.packageName) } ?: return@Ready
            // Only into the chat the user approved, in case something else came to the front.
            if (again.topPackage() == WHATSAPP_PACKAGE) again.run(AppStep.Tap(sendLabel))
        }
    }

    private fun search(control: AppControl, chat: String): String? {
        val box = SEARCH_LABELS.firstNotNullOfOrNull { control.labelOf(it) } ?: return null
        if (control.run(AppStep.Tap(box)) !is StepOutcome.Done) return null
        SystemClock.sleep(SETTLE_MS)
        poll(OPEN_TIMEOUT_MS) { control.run(AppStep.Type(chat, null)) as? StepOutcome.Done } ?: return null
        SystemClock.sleep(SETTLE_MS)
        return poll(OPEN_TIMEOUT_MS) { control.labelOf(chat) }
    }

    private companion object {
        const val SETTLE_MS = 1_000L
        const val TYPE_SETTLE_MS = 500L
        val SEARCH_LABELS = listOf("Buscar", "Search", "Preguntar a Meta AI o buscar", "Ask Meta AI or Search")
        val SEND_LABELS = listOf("Enviar", "Send")
    }
}

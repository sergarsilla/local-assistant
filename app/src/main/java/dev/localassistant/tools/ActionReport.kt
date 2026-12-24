package dev.localassistant.tools

import dev.localassistant.commands.Command
import dev.localassistant.commands.SpokenMoment
import org.json.JSONArray
import org.json.JSONObject

/** Puts what an action really returned into a sentence, failures included. */
internal object ActionReport {
    fun of(command: Command.Action, result: JSONObject, spanish: Boolean): String {
        result.text(NO_SUCH_CHAT)?.let { return if (spanish) "No encuentro ningún chat de WhatsApp que se llame $it." else "There is no WhatsApp chat called $it." }
        result.text(NOT_ON_WHATSAPP)?.let { return if (spanish) "$it no tiene WhatsApp." else "$it is not on WhatsApp." }
        result.text(NO_SUCH_CONTACT)?.let { return if (spanish) "No tengo ningún contacto que se llame $it." else "There is no contact called $it." }
        result.text(NO_SUCH_APP)?.let { return if (spanish) "No encuentro ninguna app que se llame $it." else "There is no app called $it." }
        result.text(NOT_ON_SCREEN)?.let { return if (spanish) "No veo «$it» en la pantalla." else "I can't see “$it” on the screen." }
        result.optJSONArray(CANDIDATES)?.let { names ->
            val listed = SpokenMoment.listed(names.strings(), spanish)
            return if (spanish) "Hay varios: $listed. Dímelo con el nombre completo." else "There are several: $listed. Say the full name."
        }
        if (result.has("error")) {
            return when (command.tool) {
                "call_contact" -> if (spanish) "No he podido abrir la llamada. Revisa el permiso de Contactos en Ajustes." else "I couldn't open the call. Check the Contacts permission in Settings."
                "send_message" -> if (spanish) "No he podido preparar el mensaje: no se ha enviado nada." else "I couldn't prepare the message: nothing was sent."
                "use_app" -> if (spanish) "No he podido hacerlo en esa app. Revisa «Leer y usar otras apps» en Ajustes." else "I couldn't do that in the app. Check Read and use other apps in Settings."
                else -> if (spanish) "No he podido hacerlo." else "I couldn't do that."
            }
        }
        if (result.has("waiting_for_user")) return if (spanish) "Míralo y toca Confirmar para enviarlo." else "Check it and tap Confirm to send it."
        val resolved = result.text(RESOLVED) ?: return command.confirmation
        return command.subject?.let { command.confirmation.replace(it, resolved) } ?: command.confirmation
    }

    private fun JSONObject.text(key: String) = optString(key).takeIf { it.isNotEmpty() }

    private fun JSONArray.strings() = (0 until length()).map(::getString).distinct()
}

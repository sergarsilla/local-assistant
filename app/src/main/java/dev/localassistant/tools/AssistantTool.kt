package dev.localassistant.tools

import org.json.JSONObject

/** Something the app does on the phone. Only the app runs these, from an order it understood. */
interface PhoneAction {
    val name: String

    /** Runs it and returns a compact JSON result. */
    fun run(arguments: JSONObject): String
}

/**
 * Something the language model may call by itself mid-answer. Being a separate type is the point:
 * these only look things up, and nothing that acts on the phone can be handed to a model.
 */
interface AssistantTool : PhoneAction {
    /** OpenAPI-style description: {"name":…, "description":…, "parameters":{…}}. */
    fun describe(): String
}

/** Reports what a tool is doing so the panel can show it. */
fun interface ToolActivityListener {
    fun onToolStarted(name: String, summary: String)
}

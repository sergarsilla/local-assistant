package dev.localassistant.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import dev.localassistant.screen.AppControl
import dev.localassistant.screen.AppReaderService
import java.util.Calendar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Starts an activity through whoever is allowed to do it right now. */
fun interface ActivityLauncher {
    /** [leavesPanel] is true when the activity shows its own screen, so the panel should close. */
    fun launch(intent: Intent, leavesPanel: Boolean)
}

/** What a proposed action does, so the panel can phrase its question and pick an icon. */
enum class ActionKind { MESSAGE, CALENDAR_EVENT, SEND, DELETE, PAY, CONFIRM }

/**
 * An action the model proposed; it only runs when the user taps it. Either an [intent] for another
 * app to handle, or a step to [perform] inside the app on screen.
 */
data class PendingAction(
    val kind: ActionKind,
    val detail: String,
    val intent: Intent? = null,
    val perform: (() -> Unit)? = null,
    /** Takes back what preparing it left in another app, such as text typed into a chat. */
    val undo: (() -> Unit)? = null,
)

/** Holds the action waiting for confirmation in the panel. */
class ActionQueue {
    private val _pending = MutableStateFlow<PendingAction?>(null)
    val pending: StateFlow<PendingAction?> = _pending.asStateFlow()

    fun propose(action: PendingAction) {
        _pending.value = action
    }

    fun clear() {
        _pending.value = null
    }

    fun confirm(launcher: ActivityLauncher, inApp: (() -> Unit) -> Unit) {
        val action = _pending.value ?: return
        _pending.value = null
        action.intent?.let { launcher.launch(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), true) }
        action.perform?.let(inApp)
    }
}

/** Timers start straight away: they are trivially reversible and asking would only get in the way. */
class TimerTool(private val launcher: ActivityLauncher, private val listener: ToolActivityListener) : AssistantTool {
    override val name = "set_timer"

    override fun describe() = """
        {"name":"set_timer",
         "description":"Start a countdown timer.",
         "parameters":{"type":"object","properties":{
           "seconds":{"type":"integer"},
           "label":{"type":"string"}},
          "required":["seconds"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val seconds = arguments.optInt("seconds")
        if (seconds !in 1..86_400) return JSONObject().put("error", "seconds out of range").toString()
        val label = arguments.optString("label").ifBlank { null }
        listener.onToolStarted(name, label ?: "${seconds}s")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(launcher, intent, "timer started", leavesPanel = false)
    }
}

class AlarmTool(private val launcher: ActivityLauncher, private val listener: ToolActivityListener) : AssistantTool {
    override val name = "set_alarm"

    override fun describe() = """
        {"name":"set_alarm",
         "description":"Set an alarm that rings at the next time the clock shows this time, within 24 hours. For a reminder on another day, or any reminder with a date, use create_calendar_event instead.",
         "parameters":{"type":"object","properties":{
           "hour":{"type":"integer","description":"0-23"},
           "minute":{"type":"integer","description":"0-59"},
           "label":{"type":"string"}},
          "required":["hour","minute"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val hour = arguments.optInt("hour", -1)
        val minute = arguments.optInt("minute", -1)
        if (hour !in 0..23 || minute !in 0..59) return JSONObject().put("error", "invalid time").toString()
        val label = arguments.optString("label").ifBlank { null }
        listener.onToolStarted(name, "%02d:%02d".format(hour, minute))
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val now = Calendar.getInstance()
        val later = hour * 60 + minute > now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        // The model told the user an alarm at 00:00 was on the day they asked for; say when it really rings.
        val day = if (later) "today" else "tomorrow"
        return start(launcher, intent, "alarm set for %02d:%02d %s".format(hour, minute, day), leavesPanel = false)
    }
}

class OpenAppTool(
    private val context: Context,
    private val launcher: ActivityLauncher,
    private val aside: PanelAside,
    private val listener: ToolActivityListener,
) : AssistantTool {
    override val name = "open_app"

    override fun describe() = """
        {"name":"open_app",
         "description":"Open an installed app for the user. To find out what an app shows, use read_app instead.",
         "parameters":{"type":"object","properties":{
           "name":{"type":"string","description":"App name."}},
          "required":["name"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        if (AppMatcher.normalize(arguments.optString("name")).isEmpty()) {
            return JSONObject().put("error", "missing name").toString()
        }
        listener.onToolStarted(name, arguments.optString("name"))
        val packages = context.packageManager
        val installed = InstalledLaunchers.list(context)
        val match = InstalledLaunchers.find(context, arguments.optString("name"), installed)
            // The model may use another language for the app name, so it gets the real list to retry.
            ?: return JSONObject()
                .put("error", "app not found")
                .put("installed_apps", JSONArray(installed.map { it.second }.sorted().take(MAX_LISTED_APPS)))
                .toString()
        val intent = packages.getLaunchIntentForPackage(match.first)
            ?: return JSONObject().put("error", "app cannot be opened").toString()
        // The panel only steps aside: "open Settings and go to Battery" goes on in the same turn.
        return aside.during {
            val opened = start(launcher, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "opened ${match.second}", false, match.second)
            withLabels(opened, match.first)
        }
    }

    /**
     * What can be tapped in the app just opened, so a next step uses the words on screen: the
     * screen may be in another language than the user's ("Battery" for "batería").
     */
    private fun withLabels(result: String, pkg: String): String {
        val reader = AppReaderService.instance ?: return result
        val control = AppControl(reader, context.packageName)
        val labels = poll(OPEN_TIMEOUT_MS) {
            control.takeIf { it.topPackage() == pkg }?.tappableLabels()?.takeIf { it.isNotEmpty() }
        } ?: return result
        return JSONObject(result).put("labels", JSONArray(labels)).toString()
    }

    private companion object {
        const val MAX_LISTED_APPS = 40
    }
}

/** Finds the installed app a spoken name refers to. */
object AppMatcher {
    private const val STEM_LENGTH = 5
    private const val MIN_WORD = 3
    private const val WORD_WEIGHT = 10
    private const val PACKAGE_ONLY = 100

    /** The best match among (package, label) pairs, or null when nothing plausible is installed. */
    fun best(name: String, apps: List<Pair<String, String>>): Pair<String, String>? {
        val wanted = normalize(name)
        if (wanted.isEmpty()) return null
        return apps
            .map { it to score(normalize(it.second), it.first, wanted) }
            .filter { (_, score) -> score < Int.MAX_VALUE }
            .minByOrNull { (_, score) -> score }
            ?.first
    }

    /**
     * Lower is better. Words of the request that the app name covers weigh most, and extra words
     * in the app name break ties: "google maps" then picks "Maps" over "Google Play Store".
     */
    private fun score(label: String, packageName: String, wanted: String): Int {
        if (label == wanted) return 0
        val wantedWords = wanted.split(' ').filter { it.length >= MIN_WORD }
        val labelWords = label.split(' ', '.', '-').filter { it.isNotEmpty() }
        if (wantedWords.isEmpty() || labelWords.isEmpty()) return Int.MAX_VALUE
        // A word matches when both share a long enough stem, which also covers "calculadora"
        // against "Calculator". Short words have to match whole: "door" opened DoorDash.
        val matched = wantedWords.count { word ->
            labelWords.any { it == word || sharedPrefix(it, word) >= STEM_LENGTH }
        }
        val packageWord = wanted.replace(" ", "")
        if (matched == 0) return if (packageName.split('.').any { it == packageWord }) PACKAGE_ONLY else Int.MAX_VALUE
        return (wantedWords.size - matched) * WORD_WEIGHT + (labelWords.size - matched) + 1
    }

    private fun sharedPrefix(a: String, b: String): Int {
        val limit = minOf(a.length, b.length)
        var i = 0
        while (i < limit && a[i] == b[i]) i++
        return i
    }

    fun normalize(text: String) =
        java.text.Normalizer.normalize(text.lowercase().trim(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
}

/**
 * Adds an event or reminder straight to the calendar the user picked. Without a calendar on the
 * phone it falls back to the calendar app's own form, which the user confirms and saves.
 */
class CalendarTool(
    private val queue: ActionQueue,
    private val calendars: CalendarStore,
    private val preferences: AppPreferences,
    private val listener: ToolActivityListener,
) : AssistantTool {
    override val name = "create_calendar_event"

    override fun describe() = """
        {"name":"create_calendar_event",
         "description":"Add a calendar event or a reminder for a given day.",
         "parameters":{"type":"object","properties":{
           "title":{"type":"string"},
           "date":{"type":"string","description":"YYYY-MM-DD"},
           "time":{"type":"string","description":"HH:MM, 09:00 when no time was said"},
           "duration_minutes":{"type":"integer","description":"default 60"},
           "reminder":{"type":"boolean","description":"true for a reminder: the alert rings at the time itself"}},
          "required":["title","date"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val title = arguments.optString("title").ifBlank { return invalid("missing title") }
        val date = arguments.optString("date")
        val time = arguments.optString("time").ifBlank { DEFAULT_TIME }
        val start = parse(date, time) ?: return invalid("invalid date or time")
        val minutes = arguments.optInt("duration_minutes", 60).coerceIn(5, 24 * 60)
        val alert = if (arguments.optBoolean("reminder")) 0 else EVENT_ALERT_MINUTES
        listener.onToolStarted(name, "$title · $date $time")
        val calendar = calendars.writable().let { all -> all.firstOrNull { it.id == preferences.calendarId.value } ?: all.firstOrNull() }
        if (calendar != null) {
            if (!calendars.insert(calendar.id, title, start, start + minutes * 60_000L, alert)) {
                return invalid("the calendar ${calendar.name} did not accept the event")
            }
            return JSONObject()
                .put("status", "added to the calendar ${calendar.name}")
                .put("date", date)
                .put("time", time)
                .toString()
        }
        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + minutes * 60_000L)
        queue.propose(PendingAction(ActionKind.CALENDAR_EVENT, "$title · $date $time", intent))
        return JSONObject()
            .put("status", "waiting for the user to confirm, then save it in the calendar app")
            .put(CONFIRM_ON_SCREEN, true)
            .put("date", date)
            .put("time", time)
            .toString()
    }

    private companion object {
        const val DEFAULT_TIME = "09:00"
        const val EVENT_ALERT_MINUTES = 10
    }

    private fun parse(date: String, time: String): Long? {
        val day = Regex("(\\d{4})-(\\d{2})-(\\d{2})").find(date)?.destructured ?: return null
        val clock = Regex("(\\d{1,2}):(\\d{2})").find(time)?.destructured ?: return null
        val (year, month, dayOfMonth) = day
        val (hour, minute) = clock
        return Calendar.getInstance().apply {
            set(year.toInt(), month.toInt() - 1, dayOfMonth.toInt(), hour.toInt(), minute.toInt(), 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun invalid(reason: String) = JSONObject().put("error", reason).toString()
}

/** Set when a prepared action still waits for the user's tap in the panel. */
const val CONFIRM_ON_SCREEN = "confirm_on_screen"

/** Set in a send_message error when WhatsApp has no chat by that name. */
const val NO_SUCH_CHAT = "no_such_chat"

/** Set in a send_message error when the person is a contact without WhatsApp. */
const val NOT_ON_WHATSAPP = "not_on_whatsapp"

class SendMessageTool(
    private val queue: ActionQueue,
    private val contacts: ContactsDirectory,
    private val preferences: AppPreferences,
    private val installed: InstalledApps,
    private val listener: ToolActivityListener,
    private val whatsApp: WhatsAppChat? = null,
    private val aside: PanelAside? = null,
) : AssistantTool {
    override val name = "send_message"

    override fun describe() = """
        {"name":"send_message",
         "description":"Prepare a message to a person or a group chat for the user to confirm.",
         "parameters":{"type":"object","properties":{
           "recipient":{"type":"string","description":"Contact name, group name or phone number."},
           "text":{"type":"string"},
           "app":{"type":"string","description":"whatsapp or sms, when the user names one."}},
          "required":["recipient","text"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val recipient = arguments.optString("recipient").ifBlank { return error("missing recipient") }
        val text = arguments.optString("text").ifBlank { return error("missing text") }
        listener.onToolStarted(name, recipient)
        val named = arguments.optString("app").lowercase()
        val app = when {
            "whatsapp" in named -> MessagingApp.WHATSAPP
            "sms" in named || "mensaje" in named -> MessagingApp.SMS
            else -> preferences.messagingApp.value
        }
        var shownAs = recipient
        val resolved = resolveRecipient(recipient, contacts)
        // A group, or someone missing from the contacts: WhatsApp itself may still know the chat.
        if (resolved !is Recipient.Found) inWhatsApp(app, recipient, text)?.let { return it }
        val number = when (resolved) {
            is Recipient.Found -> resolved.contact.also { shownAs = it.name }.number
            is Recipient.Unresolved -> return resolved.json
            // Without the permission the messaging app asks who to send it to.
            Recipient.NoPermission -> ""
        }
        val route = AppRouting.message(app, installed.whatsAppInstalled(), number)
        val intent = when (route) {
            MessageRoute.Sms -> Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}"))
                .putExtra("sms_body", text)
            is MessageRoute.WhatsAppChat ->
                Intent(Intent.ACTION_VIEW, Uri.parse(AppRouting.whatsAppChatUrl(route.digits, Uri.encode(text))))
                    .setPackage(WHATSAPP_PACKAGE)
            MessageRoute.WhatsAppShare -> Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text)
                .setPackage(WHATSAPP_PACKAGE)
        }
        // The card names who it will really go to, which is not always who was said.
        queue.propose(PendingAction(ActionKind.MESSAGE, "$shownAs: $text", intent))
        return JSONObject().put("status", "waiting for the user to confirm").put(RESOLVED, shownAs).toString()
    }

    /** The tool's answer when the message was written in WhatsApp itself; null to fall back to an intent. */
    private fun inWhatsApp(app: MessagingApp, chat: String, text: String): String? {
        val writer = whatsApp?.takeIf { it.available } ?: return null
        val panel = aside ?: return null
        if (app != MessagingApp.WHATSAPP || !installed.whatsAppInstalled()) return null
        return panel.during {
            when (val outcome = writer.prepare(chat, text)) {
                is WhatsAppChat.Outcome.Failed -> JSONObject()
                    .put("error", outcome.why)
                    .apply { outcome.missingChat?.let { put(NO_SUCH_CHAT, it) } }
                    .apply { outcome.notOnWhatsApp?.let { put(NOT_ON_WHATSAPP, it) } }
                    .toString()
                is WhatsAppChat.Outcome.Ready -> {
                    queue.propose(
                        PendingAction(
                            ActionKind.SEND,
                            "«$text» · ${outcome.chat} · WhatsApp",
                            perform = outcome.send,
                            undo = outcome.clear,
                        ),
                    )
                    JSONObject()
                        .put("waiting_for_user", "the user must confirm sending it to ${outcome.chat} on the card in the panel")
                        .put(RESOLVED, outcome.chat)
                        .toString()
                }
            }
        }
    }
}

/** Opens the dialer with the number filled in; the call starts only when the user taps it. */
class CallTool(
    private val launcher: ActivityLauncher,
    private val contacts: ContactsDirectory,
    private val listener: ToolActivityListener,
) : AssistantTool {
    override val name = "call_contact"

    override fun describe() = """
        {"name":"call_contact",
         "description":"Open the dialer to call a contact or number.",
         "parameters":{"type":"object","properties":{
           "recipient":{"type":"string","description":"Contact name or phone number."}},
          "required":["recipient"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val recipient = arguments.optString("recipient").ifBlank { return error("missing recipient") }
        listener.onToolStarted(name, recipient)
        val contact = when (val resolved = resolveRecipient(recipient, contacts)) {
            is Recipient.Found -> resolved.contact
            is Recipient.Unresolved -> return resolved.json
            Recipient.NoPermission -> return error(
                "the assistant may not read contacts; tell the user to turn on Contacts in the assistant's " +
                    "Settings, under Permissions, or to say the phone number",
            )
        }
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(contact.number)}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(launcher, intent, "dialer opened for ${contact.name}; the user taps to call", resolved = contact.name)
    }
}

private sealed interface Recipient {
    data class Found(val contact: Contact) : Recipient
    data class Unresolved(val json: String) : Recipient
    data object NoPermission : Recipient
}

/**
 * Turns what the model wrote into a phone number. Several matches go back to the model so it can
 * ask which one; guessing would message the wrong person.
 */
private fun resolveRecipient(recipient: String, contacts: ContactsDirectory): Recipient {
    if (ContactMatcher.looksLikeNumber(recipient)) return Recipient.Found(Contact(recipient, recipient))
    if (!contacts.hasPermission()) return Recipient.NoPermission
    val matches = contacts.find(recipient)
    return when (matches.size) {
        0 -> Recipient.Unresolved(error("no contact matches '$recipient'"))
        1 -> Recipient.Found(matches.single())
        else -> Recipient.Unresolved(
            JSONObject()
                .put("error", "several contacts match; ask the user which one")
                .put("candidates", JSONArray(matches.take(MAX_CANDIDATES).map { it.name }))
                .toString(),
        )
    }
}

private const val MAX_CANDIDATES = 5

private fun error(message: String) = JSONObject().put("error", message).toString()

/** Navigation and places go to the maps app the user picked, or to whichever one Android offers. */
class MapsTool(
    private val preferences: AppPreferences,
    private val installed: InstalledApps,
    private val launcher: ActivityLauncher,
    private val listener: ToolActivityListener,
) : AssistantTool {
    override val name = "open_maps"

    override fun describe() = """
        {"name":"open_maps",
         "description":"Show a place on the map or navigate to it.",
         "parameters":{"type":"object","properties":{
           "destination":{"type":"string"},
           "navigate":{"type":"boolean","description":"default true"},
           "mode":{"type":"string","description":"driving|walking|bicycling|transit"}},
          "required":["destination"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val destination = arguments.optString("destination").ifBlank {
            return JSONObject().put("error", "missing destination").toString()
        }
        val navigate = arguments.optBoolean("navigate", true)
        listener.onToolStarted(name, destination)
        val query = Uri.encode(destination)
        val mode = when (arguments.optString("mode")) {
            "walking" -> "w"
            "bicycling" -> "b"
            "transit" -> "r"
            else -> "d"
        }
        fun intent(route: MapsRoute) =
            Intent(Intent.ACTION_VIEW, Uri.parse(AppRouting.mapsUri(route.scheme, query, mode)))
                .setPackage(route.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val route = AppRouting.maps(navigate, preferences.mapsPackage.value) { installed.handles(intent(it)) }
            ?: return JSONObject().put("error", "no maps app installed").toString()
        return start(launcher, intent(route), if (navigate) "navigating to $destination" else "showing $destination")
    }
}

/**
 * Shows search results inside a site's app, or in the browser when it has none. A link rather
 * than an app is what is opened, so whichever client the phone has for that site takes it.
 */
class SiteSearchTool(private val launcher: ActivityLauncher, private val listener: ToolActivityListener) : AssistantTool {
    override val name = "search_site"

    override fun describe() = """
        {"name":"search_site",
         "description":"Show search results on a site, in its app if installed. Use web for anything else.",
         "parameters":{"type":"object","properties":{
           "site":{"type":"string","enum":["youtube","amazon","aliexpress","wikipedia","web"]},
           "query":{"type":"string"}},
          "required":["site","query"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val query = arguments.optString("query").ifBlank { return error("missing query") }
        val site = arguments.optString("site").ifBlank { "web" }
        val url = SiteSearch.url(site, query, java.util.Locale.getDefault()) ?: return error("unknown site '$site'")
        listener.onToolStarted(name, "$site: $query")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(launcher, intent, "showing $site results for $query")
    }
}

/** Search result pages per site, kept free of Android types so they can be tested. */
object SiteSearch {
    fun url(site: String, query: String, locale: java.util.Locale): String? {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        return when (site.lowercase()) {
            "youtube" -> "https://www.youtube.com/results?search_query=$q"
            "amazon" -> "https://www.${amazonDomain(locale.country)}/s?k=$q"
            "aliexpress" -> "https://www.aliexpress.com/wholesale?SearchText=$q"
            "wikipedia" -> "https://${locale.language.ifBlank { "en" }}.wikipedia.org/w/index.php?search=$q"
            "web" -> "https://duckduckgo.com/?q=$q"
            else -> null
        }
    }

    /** The user's own store: amazon.com prices and stock do not apply in Spain. */
    private fun amazonDomain(country: String) = when (country.uppercase()) {
        "ES" -> "amazon.es"
        "GB", "UK" -> "amazon.co.uk"
        "DE", "AT" -> "amazon.de"
        "FR", "BE" -> "amazon.fr"
        "IT" -> "amazon.it"
        "NL" -> "amazon.nl"
        "MX" -> "amazon.com.mx"
        else -> "amazon.com"
    }
}

/**
 * Opens a web address, usually one a search returned. Only https: the model passing on a link
 * is the one case where an address comes from outside the user's own words.
 */
class OpenLinkTool(private val launcher: ActivityLauncher, private val listener: ToolActivityListener) : AssistantTool {
    override val name = "open_link"

    override fun describe() = """
        {"name":"open_link",
         "description":"Open a web page, such as one found by web_search, in its app or the browser.",
         "parameters":{"type":"object","properties":{
           "url":{"type":"string","description":"https address"}},
          "required":["url"]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val url = arguments.optString("url").trim()
        val uri = Uri.parse(url)
        if (uri.scheme != "https" || uri.host.isNullOrBlank()) return error("only https addresses can be opened")
        listener.onToolStarted(name, uri.host!!)
        return start(launcher, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "opened ${uri.host}")
    }
}

/** Key of the contact or app an action actually went to, when a name was resolved. */
const val RESOLVED = "resolved"

private fun start(
    launcher: ActivityLauncher,
    intent: Intent,
    done: String,
    leavesPanel: Boolean = true,
    resolved: String? = null,
): String = runCatching {
    launcher.launch(intent, leavesPanel)
    JSONObject().put("status", done).apply { resolved?.let { put(RESOLVED, it) } }.toString()
}.getOrElse { JSONObject().put("error", it.message ?: "could not start the action").toString() }

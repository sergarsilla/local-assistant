package dev.localassistant.tools

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.SystemClock
import dev.localassistant.screen.AppControl
import dev.localassistant.screen.AppReaderService
import dev.localassistant.screen.AppStep
import dev.localassistant.screen.StepOutcome
import java.util.Locale
import org.json.JSONObject

/**
 * Reads what an app shows, opening it first when one is named. The panel steps aside while it
 * reads and comes back with the answer in the same conversation.
 */
class ReadAppTool(
    private val context: Context,
    private val launcher: ActivityLauncher,
    private val aside: PanelAside,
    private val listener: ToolActivityListener,
) : AssistantTool {
    override val name = "read_app"

    override fun describe() = """
        {"name":"read_app",
         "description":"Read the text an app shows, e.g. the latest chats in WhatsApp. Opens the app first if named; without a name reads the app under the assistant.",
         "parameters":{"type":"object","properties":{
           "app":{"type":"string","description":"App name, optional."},
           "section":{"type":"string","description":"Part of the app to open first, such as orders, when asked about it."}},
          "required":[]}}
    """.trimIndent()

    override fun run(arguments: JSONObject): String {
        val reader = AppReaderService.instance
            ?: return error(
                "reading other apps is turned off; tell the user to turn on Read and use other apps in the assistant's " +
                    "Settings, under Permissions",
            )
        val wanted = arguments.optString("app").trim()
        val own = context.packageName
        if (wanted.isEmpty()) {
            listener.onToolStarted(name, "")
            return aside.during {
                val screen = poll(SETTLE_TIMEOUT_MS) { reader.read(own) }
                    ?: return@during error("no app is open under the assistant")
                result(screen.packageName, screen.text)
            }
        }
        val (pkg, label) = InstalledLaunchers.find(context, wanted) ?: return error("app not found: $wanted")
        listener.onToolStarted(name, label)
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            // From its main screen: resumed, Settings came back on System update, another app's screen.
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ?: return error("$label cannot be opened")
        return aside.during {
            runCatching { launcher.launch(intent, leavesPanel = false) }
                .onFailure { return@during error("could not open $label") }
            // An app opening from cold takes a few seconds to draw anything worth reading.
            var screen = poll(OPEN_TIMEOUT_MS) { reader.read(own, onlyPackage = pkg) }
                ?: return@during error("$label opened but showed nothing readable")
            val section = arguments.optString("section").trim()
            if (section.isNotEmpty()) {
                val opened = openSection(AppControl(reader, own), section)
                if (opened) {
                    SystemClock.sleep(SECTION_SETTLE_MS)
                    screen = poll(OPEN_TIMEOUT_MS) { reader.read(own) } ?: screen
                } else {
                    return@during JSONObject(result(label, screen.text))
                        .put("note", "no part of $label is called $section; this is its main screen, say so if it does not answer the question")
                        .toString()
                }
            }
            result(label, screen.text)
        }
    }

    /**
     * Taps the part of the app named [section]. Shops keep orders under the account tab, so
     * that is tried when the main screen does not show it.
     */
    private fun openSection(control: AppControl, section: String): Boolean {
        fun tapSection() = control.sectionLabelOf(section)?.let { control.run(AppStep.Tap(it)) is StepOutcome.Done } == true
        val opened = tapSection() || run {
            val account = ACCOUNT_LABELS.firstNotNullOfOrNull { control.labelOf(it) } ?: return false
            if (control.run(AppStep.Tap(account)) !is StepOutcome.Done) return false
            poll(OPEN_TIMEOUT_MS) { tapSection().takeIf { it } } == true
        }
        if (!opened) return false
        // A heading such as "Mis pedidos" often does nothing; its "Ver todo" link opens the list.
        SystemClock.sleep(SECTION_SETTLE_MS)
        if (control.sectionLabelOf(section) != null) {
            SEE_ALL_LABELS.firstNotNullOfOrNull { control.labelOf(it) }?.let { control.run(AppStep.Tap(it)) }
        }
        return true
    }

    private fun result(app: String, text: String) =
        JSONObject().put("app", app).put("text", text).put("numbers", COPY_NUMBERS).put(RESOLVED, app).toString()

    private fun error(message: String) = JSONObject().put("error", message).toString()

    private companion object {
        const val SETTLE_TIMEOUT_MS = 2_000L
        const val SECTION_SETTLE_MS = 1_500L
        val SEE_ALL_LABELS = listOf("Ver todo", "Ver todos", "Ver más", "See all", "View all")
        val ACCOUNT_LABELS = listOf("Mi cuenta", "Cuenta", "Perfil", "Tú", "Yo", "Account", "My account", "Profile", "You")
    }
}

internal const val OPEN_TIMEOUT_MS = 6_000L

/** Left alone, the model wrote 87,22 GB as "ochenta y siete mil doscientos veinte". */
internal const val COPY_NUMBERS = "copy any number you use exactly as the screen writes it, in digits with its unit"
private const val POLL_MS = 300L

/** Asks [read] every few hundred milliseconds until it answers or [timeoutMs] runs out. */
internal fun <T> poll(timeoutMs: Long, read: () -> T?): T? {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (SystemClock.elapsedRealtime() < deadline) {
        SystemClock.sleep(POLL_MS)
        read()?.let { return it }
    }
    return null
}

/** Runs work that needs the panel out of the way, bringing it back afterwards. */
fun interface PanelAside {
    fun during(work: () -> String): String
}

/** Installed apps with a launcher icon, as (package, label). */
object InstalledLaunchers {
    /** Languages the assistant is spoken to in, whatever language the phone itself uses. */
    private val SPOKEN = listOf(Locale.forLanguageTag("es"), Locale.ENGLISH)

    fun list(context: Context): List<Pair<String, String>> {
        val packages = context.packageManager
        return launchers(context)
            .map { it.packageName to packages.getApplicationLabel(it).toString() }
            .distinctBy { it.first }
    }

    /**
     * The app the user means. Labels follow the phone's language, which need not be the one the
     * user speaks: "ajustes" has to find "Settings" on a phone set to English.
     */
    fun find(
        context: Context,
        name: String,
        installed: List<Pair<String, String>> = list(context),
    ): Pair<String, String>? {
        AppMatcher.best(name, installed)?.let { match ->
            if (AppMatcher.normalize(match.second) == AppMatcher.normalize(name)) return match
        }
        return AppMatcher.best(name, installed + SPOKEN.flatMap { labelsIn(context, it) })
    }

    private fun labelsIn(context: Context, locale: Locale): List<Pair<String, String>> {
        val packages = context.packageManager
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return launchers(context).mapNotNull { app ->
            if (app.labelRes == 0) return@mapNotNull null
            runCatching { packages.getResourcesForApplication(app, config).getString(app.labelRes) }
                .getOrNull()
                ?.let { app.packageName to it }
        }.distinctBy { it.first }
    }

    private fun launchers(context: Context): List<ApplicationInfo> =
        context.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.applicationInfo }
}

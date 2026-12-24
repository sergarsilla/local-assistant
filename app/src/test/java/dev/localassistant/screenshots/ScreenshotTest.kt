package dev.localassistant.screenshots

import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.captureRoboImage
import dev.localassistant.history.ConversationSummary
import dev.localassistant.llm.ChatError
import dev.localassistant.llm.ContextState
import dev.localassistant.llm.EngineState
import dev.localassistant.llm.Role
import dev.localassistant.llm.UiMessage
import dev.localassistant.models.Catalog
import dev.localassistant.models.ModelFormat
import dev.localassistant.models.TransferState
import dev.localassistant.system.SystemStatus
import dev.localassistant.tools.ActionKind
import dev.localassistant.tools.PendingAction
import dev.localassistant.tools.ToolActivity
import dev.localassistant.ui.history.ConversationDetail
import dev.localassistant.ui.history.HistoryActions
import dev.localassistant.ui.history.HistoryGrouping
import dev.localassistant.ui.history.HistoryScreen
import dev.localassistant.ui.history.HistoryUiState
import dev.localassistant.ui.home.HomeActions
import dev.localassistant.ui.home.HomeScreen
import dev.localassistant.ui.home.HomeUiState
import dev.localassistant.ui.home.SetupStep
import dev.localassistant.ui.home.StepId
import dev.localassistant.ui.home.StepState
import dev.localassistant.ui.keyboard.VoiceKeyboard
import dev.localassistant.ui.keyboard.VoiceKeyboardActions
import dev.localassistant.ui.models.CatalogItemUi
import dev.localassistant.ui.models.InstalledModelUi
import dev.localassistant.ui.models.ModelsActions
import dev.localassistant.ui.models.ModelsScreen
import dev.localassistant.ui.models.ModelsUiState
import dev.localassistant.ui.panel.PanelActions
import dev.localassistant.ui.panel.PanelScreen
import dev.localassistant.ui.panel.PanelUiState
import dev.localassistant.ui.panel.Suggestion
import dev.localassistant.ui.settings.SettingsActions
import dev.localassistant.ui.settings.SettingsScreen
import dev.localassistant.tools.AppChoice
import dev.localassistant.ui.settings.AppsUi
import dev.localassistant.ui.settings.PackUi
import dev.localassistant.ui.settings.SettingsUiState
import dev.localassistant.voice.VoicePack
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import dev.localassistant.ui.theme.AssistantIcons
import dev.localassistant.ui.theme.AssistantTheme
import dev.localassistant.voice.DictationState
import dev.localassistant.voice.VoiceState
import java.lang.reflect.Proxy
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders every screen in its important states. Run with `-Proborazzi.test.record=true`; the
 * images land in app/build/outputs/roborazzi and CI publishes them, so the UI can be reviewed
 * without a phone and regressions show up as image diffs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w411dp-h914dp-xxhdpi")
class ScreenshotTest {

    /** An animation that never ends would keep the capture waiting for a quiet screen for ever. */
    @Before
    fun turnAnimationsOff() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    @Test fun panelEmpty() = capture("panel_empty") { PanelScreen(panel, noop<PanelActions>()) }

    @Test fun panelConversation() = capture("panel_conversation") {
        PanelScreen(
            panel.copy(
                messages = listOf(
                    UiMessage(Role.USER, "¿Qué es un agujero negro? Explícamelo corto"),
                    UiMessage(
                        Role.ASSISTANT,
                        "Un **agujero negro** es una región del espacio donde la gravedad es tan intensa que " +
                            "nada escapa, ni siquiera la luz.\n\n- Se forma al colapsar una estrella muy masiva.\n" +
                            "- Su borde se llama *horizonte de sucesos*.",
                    ),
                    UiMessage(Role.USER, "Pon un temporizador de 10 minutos"),
                    UiMessage(Role.ASSISTANT, "", streaming = true),
                ),
                generating = true,
                toolActivity = ToolActivity("set_timer", "10 min"),
            ),
            noop<PanelActions>(),
        )
    }

    @Test fun panelListening() = capture("panel_listening") {
        PanelScreen(panel.copy(voice = VoiceState.Listening(level = 0.06f, hearingSpeech = true), screenAvailable = true), noop<PanelActions>(), level = { 0.06f })
    }

    @Test fun panelAction() = capture("panel_action") {
        PanelScreen(
            panel.copy(
                messages = listOf(
                    UiMessage(Role.USER, "Escribe a Ana que llego en diez minutos"),
                    UiMessage(Role.ASSISTANT, "Te he preparado el mensaje para Ana. ¿Lo envío?"),
                ),
                pendingAction = PendingAction(ActionKind.MESSAGE, "Llego en diez minutos · Ana García", Intent()),
            ),
            noop<PanelActions>(),
        )
    }

    @Test fun panelContextFull() = capture("panel_context_full") {
        PanelScreen(
            panel.copy(
                messages = listOf(
                    UiMessage(Role.USER, "¿Y cuál de los dos gasta menos batería?"),
                    UiMessage(Role.ASSISTANT, "El segundo: su pantalla consume menos y la batería es más grande."),
                ),
                context = ContextState(fill = 0.82f),
            ),
            noop<PanelActions>(),
        )
    }

    @Test fun panelNoModel() = capture("panel_no_model") {
        PanelScreen(panel.copy(engine = EngineState.NoModel, error = ChatError.NoModel, voice = VoiceState.NeedsModel), noop<PanelActions>())
    }

    @Test fun panelTranscribing() = capture("panel_transcribing") {
        PanelScreen(panel.copy(voice = VoiceState.Transcribing), noop<PanelActions>())
    }

    @Test fun panelSpeaking() = capture("panel_speaking") {
        PanelScreen(
            panel.copy(
                messages = listOf(
                    UiMessage(Role.USER, "¿Cuánto falta para llegar a Valencia?"),
                    UiMessage(Role.ASSISTANT, "Unos 45 minutos si el tráfico sigue así."),
                ),
                speaking = true,
                conversationMode = true,
            ),
            noop<PanelActions>(),
        )
    }

    @Test fun liveReady() = capture("live_ready") {
        PanelScreen(panel.copy(conversationMode = true, screenAvailable = true, voice = VoiceState.Listening(0.05f, true)), noop<PanelActions>(), level = { 0.05f })
    }

    @Test fun liveReminder() = capture("live_reminder") {
        PanelScreen(
            panel.copy(
                conversationMode = true,
                voice = VoiceState.Listening(0f, false),
                messages = listOf(
                    UiMessage(Role.USER, "Que mañana me avises de regar las plantas"),
                    UiMessage(Role.ASSISTANT, "¿Apunto esto?"),
                ),
                pendingAction = PendingAction(ActionKind.SCHEDULE, "Regar las plantas · mañana, viernes 25 de diciembre, a las 9:00"),
            ),
            noop<PanelActions>(),
        )
    }

    @Test fun liveMuted() = capture("live_muted") {
        PanelScreen(panel.copy(conversationMode = true, muted = true), noop<PanelActions>())
    }

    @Config(qualifiers = "+night")
    @Test fun liveReadyDark() = liveReady()

    @Config(qualifiers = "+night")
    @Test fun liveReminderDark() = liveReminder()

    @Test fun panelTyping() = capture("panel_typing") {
        PanelScreen(panel, noop<PanelActions>(), startTyping = true)
    }

    @Config(qualifiers = "+night")
    @Test fun panelConversationDark() = panelConversation()

    @Config(qualifiers = "+night")
    @Test fun panelListeningDark() = panelListening()

    @Config(qualifiers = "+night")
    @Test fun panelActionDark() = panelAction()

    @Config(qualifiers = "+night")
    @Test fun panelSpeakingDark() = panelSpeaking()

    @Test fun homeSetup() = captureScreen("home_setup") {
        HomeScreen(
            HomeUiState(
                required = listOf(
                    SetupStep(StepId.ASSISTANT, StepState.Done),
                    SetupStep(StepId.MICROPHONE, StepState.Done),
                    SetupStep(StepId.SPEECH_MODEL, StepState.Downloading(420_000_000, 671_000_000), 671_000_000),
                    SetupStep(StepId.LANGUAGE_MODEL, StepState.Todo, 2_588_147_712),
                ),
                optional = listOf(
                    SetupStep(StepId.VOICE, StepState.Todo, 81_000_000),
                    SetupStep(StepId.SCREEN, StepState.Done),
                    SetupStep(StepId.KEYBOARD, StepState.Todo),
                ),
            ),
            noop<HomeActions>(),
        )
    }

    @Test fun homeReady() = captureScreen("home_ready") {
        HomeScreen(
            HomeUiState(
                required = StepId.entries.take(4).map { SetupStep(it, StepState.Done) },
                optional = StepId.entries.drop(4).map { SetupStep(it, StepState.Done) },
                activeModel = "gemma-4-E2B-it.litertlm",
            ),
            noop<HomeActions>(),
        )
    }

    @Config(qualifiers = "+night")
    @Test fun homeSetupDark() = homeSetup()

    @Config(qualifiers = "+night")
    @Test fun homeReadyDark() = homeReady()

    @Test fun models() = captureScreen("models") {
        ModelsScreen(
            ModelsUiState(
                installed = listOf(
                    InstalledModelUi("gemma-4-E2B-it.litertlm", 2_588_147_712, ModelFormat.LITERT_LM, 51.8, contextTokens = 4096, active = true, runningOn = "GPU"),
                    InstalledModelUi("Qwen3-4B-Instruct-2507-Q4_K_M.gguf", 2_500_000_000, ModelFormat.GGUF, 9.4, contextTokens = 2048, active = false, runningOn = null),
                ),
                transfers = listOf(TransferState.Running("gemma-4-E4B-it.litertlm", 1_200_000_000, 3_660_000_000)),
                catalog = Catalog.recommended.mapIndexed { index, entry ->
                    CatalogItemUi(entry, installed = index == 0, transfer = null, fits = index != 1)
                },
                freeBytes = 23_400_000_000,
            ),
            noop<ModelsActions>(),
        )
    }

    @Test fun history() = captureScreen("history") {
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        HistoryScreen(
            HistoryUiState(
                groups = HistoryGrouping.group(
                    listOf(
                        ConversationSummary(1, now - hour, "Receta de paella para cuatro", 6),
                        ConversationSummary(2, now - 3 * hour, "Pon una alarma a las 7:30", 2),
                        ConversationSummary(3, now - 26 * hour, "Resume este artículo sobre baterías", 4),
                        ConversationSummary(4, now - 5 * 24 * hour, "¿Cómo se dice 'ventanilla' en inglés?", 2),
                    ),
                    now,
                ),
                hasConversations = true,
            ),
            noop<HistoryActions>(),
        )
    }

    @Test fun historyDetail() = captureScreen("history_detail") {
        HistoryScreen(
            HistoryUiState(
                hasConversations = true,
                detail = ConversationDetail(
                    ConversationSummary(1, System.currentTimeMillis(), "Receta de paella para cuatro", 2),
                    listOf(
                        UiMessage(Role.USER, "Receta de paella para cuatro"),
                        UiMessage(
                            Role.ASSISTANT,
                            "### Ingredientes\n1. 400 g de arroz bomba\n2. 1 l de caldo\n3. Azafrán\n\n" +
                                "Sofríe, añade el arroz y **no lo remuevas** después de echar el caldo.",
                        ),
                    ),
                ),
            ),
            noop<HistoryActions>(),
        )
    }

    @Test fun settings() = captureScreen("settings") {
        SettingsScreen(
            SettingsUiState(
                status = SystemStatus(isAssistant = true, micGranted = true, screenTextEnabled = true),
                speechPacks = listOf(
                    PackUi(VoicePack.STT_CANARY, installed = false, inUse = false, transfer = null),
                    PackUi(VoicePack.STT_PARAKEET, installed = true, inUse = true, transfer = null),
                ),
                voicesEs = listOf(
                    PackUi(VoicePack.TTS_ES_MIRO, installed = true, inUse = true, transfer = null),
                    PackUi(VoicePack.TTS_ES_SHARVARD, installed = false, inUse = false, transfer = TransferState.Running("tts-es-sharvard", 40_000_000, 95_000_000)),
                    PackUi(VoicePack.TTS_KOKORO_ES, installed = false, inUse = false, transfer = null),
                ),
                apps = AppsUi(
                    mapsChoices = listOf(AppChoice("org.example.maps", "Organic Maps"), AppChoice("org.example.osm", "OsmAnd")),
                    mapsPackage = "org.example.maps",
                    whatsAppInstalled = true,
                ),
            ),
            noop<SettingsActions>(),
        )
    }

    /** The cards below the fold, which a phone-sized capture of Settings never reaches. */
    @Config(qualifiers = "+h3000dp")
    @Test fun settingsLower() = captureScreen("settings_lower") {
        SettingsScreen(
            SettingsUiState(
                status = SystemStatus(isAssistant = true, micGranted = true, contactsGranted = false, notificationsGranted = true),
                apps = AppsUi(
                    mapsChoices = listOf(AppChoice("org.example.maps", "Organic Maps"), AppChoice("org.example.osm", "OsmAnd")),
                    mapsPackage = "org.example.maps",
                    whatsAppInstalled = true,
                ),
            ),
            noop<SettingsActions>(),
        )
    }

    @Test fun keyboard() = capture("keyboard") {
        VoiceKeyboard(DictationState.Listening(0.05f, hearingSpeech = true), noop<VoiceKeyboardActions>())
    }

    private val panel = PanelUiState(
        engine = EngineState.Ready("gemma-4-E2B-it.litertlm", 1_800, "GPU"),
        suggestions = listOf(
            Suggestion("Temporizador de 10 min", "", AssistantIcons.Timer),
            Suggestion("Alarma a las 7:30", "", AssistantIcons.Alarm),
            Suggestion("Resume la pantalla", "", AssistantIcons.Smartphone),
            Suggestion("Sorpréndeme", ""),
        ),
    )

    private fun capture(name: String, content: @Composable () -> Unit) {
        captureRoboImage("build/outputs/roborazzi/$name${if (isNight()) "_dark" else ""}.png") {
            AssistantTheme { content() }
        }
    }

    /** App screens sit on the Scaffold's background in the app; the panel draws its own. */
    private fun captureScreen(name: String, content: @Composable () -> Unit) = capture(name) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
    }

    private fun isNight(): Boolean =
        (org.robolectric.RuntimeEnvironment.getApplication().resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** An implementation of an actions interface that ignores every call. */
    private inline fun <reified T> noop(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
            // Compose compares parameters, so the Object methods must behave.
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "noop ${T::class.java.simpleName}"
                else -> null
            }
        } as T
}

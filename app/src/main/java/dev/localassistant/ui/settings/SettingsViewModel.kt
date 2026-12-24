package dev.localassistant.ui.settings

import android.app.Application
import android.app.LocaleManager
import android.os.LocaleList
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.localassistant.AssistantRuntime
import dev.localassistant.llm.Accelerator
import dev.localassistant.llm.EnginePreferences
import dev.localassistant.models.ModelDownloadService
import dev.localassistant.models.Storage
import dev.localassistant.models.TransferState
import dev.localassistant.models.Transfers
import dev.localassistant.system.SystemStatus
import dev.localassistant.tools.AppChoice
import dev.localassistant.tools.InstalledApps
import dev.localassistant.tools.CalendarChoice
import dev.localassistant.tools.CalendarStore
import dev.localassistant.tools.MessagingApp
import dev.localassistant.voice.PackKind
import dev.localassistant.voice.VoicePack
import dev.localassistant.voice.VoicePacks
import dev.localassistant.voice.VoicePreferences
import dev.localassistant.wake.WakePhrase
import dev.localassistant.wake.WakeWordPreferences
import dev.localassistant.wake.WakeWordService
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn

data class PackUi(val pack: VoicePack, val installed: Boolean, val inUse: Boolean, val transfer: TransferState?)

data class SettingsUiState(
    val status: SystemStatus = SystemStatus(),
    val voice: VoicePreferences? = null,
    val speechPacks: List<PackUi> = emptyList(),
    val voicesEs: List<PackUi> = emptyList(),
    val voicesEn: List<PackUi> = emptyList(),
    val engine: EnginePreferences = EnginePreferences(),
    val webSearch: Boolean = false,
    val saveHistory: Boolean = true,
    val wakeWord: WakeWordPreferences = WakeWordPreferences(),
    /** "" follows the system; otherwise "es" or "en". */
    val appLanguage: String = "",
    val pendingPackDelete: VoicePack? = null,
    val apps: AppsUi = AppsUi(),
)

/** The apps the assistant hands maps and messages to, and what there is to choose from. */
data class AppsUi(
    val mapsChoices: List<AppChoice> = emptyList(),
    /** Null leaves it to Android. */
    val mapsPackage: String? = null,
    val messaging: MessagingApp = MessagingApp.SMS,
    val whatsAppInstalled: Boolean = false,
    val calendars: List<CalendarChoice> = emptyList(),
    /** The calendar events go into, resolved: the picked one, or the account's own when none is. */
    val calendarId: Long? = null,
)

sealed interface SettingsEvent {
    data class NotEnoughSpace(val neededBytes: Long) : SettingsEvent
}

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val runtime = AssistantRuntime
    private val system = MutableStateFlow(SystemStatus.read(application))
    private val appLanguage = MutableStateFlow(readAppLanguage())
    private val pendingPackDelete = MutableStateFlow<VoicePack?>(null)
    private val installedApps = InstalledApps(application)
    private val mapsChoices = MutableStateFlow(installedApps.mapsApps())
    private val whatsAppInstalled = MutableStateFlow(installedApps.whatsAppInstalled())
    private val calendarStore = CalendarStore(application)
    private val calendars = MutableStateFlow(calendarStore.writable())

    private val mapsAndMessages = combine(
        mapsChoices,
        runtime.apps.mapsPackage,
        runtime.apps.messagingApp,
        whatsAppInstalled,
    ) { choices, maps, messaging, whatsApp ->
        // A maps app that was uninstalled since it was picked shows as nothing picked.
        AppsUi(choices, maps?.takeIf { chosen -> choices.any { it.packageName == chosen } }, messaging, whatsApp)
    }
    private val appsState = combine(mapsAndMessages, calendars, runtime.apps.calendarId) { apps, available, picked ->
        apps.copy(
            calendars = available,
            calendarId = available.firstOrNull { it.id == picked }?.id ?: available.firstOrNull()?.id,
        )
    }
    private val events = Channel<SettingsEvent>(Channel.BUFFERED)
    val messages: Flow<SettingsEvent> = events.receiveAsFlow()

    private val voiceState = combine(
        runtime.voiceSettings.state,
        VoicePacks.installed,
        Transfers.state,
        pendingPackDelete,
    ) { voice, installed, transfers, deleting ->
        fun ui(pack: VoicePack, inUse: Boolean) = PackUi(pack, pack in installed, inUse, transfers[pack.id])
        SettingsUiState(
            voice = voice,
            speechPacks = VoicePack.entries.filter { it.kind == PackKind.SPEECH_TO_TEXT }
                .map { ui(it, voice.activeSpeechToText == it) },
            voicesEs = VoicePack.voicesFor("es").map { ui(it, voice.voiceFor("es") == it) },
            voicesEn = VoicePack.voicesFor("en").map { ui(it, voice.voiceFor("en") == it) },
            pendingPackDelete = deleting,
        )
    }

    val state: StateFlow<SettingsUiState> = combine(
        voiceState,
        combine(system, runtime.engine.preferences, runtime.tools.webSearch, runtime.history.enabled) { a, b, c, d ->
            Quad(a, b, c, d)
        },
        runtime.wakeWord.state,
        appLanguage,
        appsState,
    ) { voice, (status, engine, webSearch, saveHistory), wake, language, apps ->
        voice.copy(
            apps = apps,
            status = status,
            engine = engine,
            webSearch = webSearch,
            saveHistory = saveHistory,
            wakeWord = wake,
            appLanguage = language,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun refresh() {
        system.value = SystemStatus.read(getApplication())
        appLanguage.value = readAppLanguage()
        mapsChoices.value = installedApps.mapsApps()
        whatsAppInstalled.value = installedApps.whatsAppInstalled()
        calendars.value = calendarStore.writable()
    }

    fun setCalendar(id: Long) = runtime.apps.setCalendarId(id)

    fun setMapsApp(packageName: String?) = runtime.apps.setMapsPackage(packageName)

    fun setMessagingApp(app: MessagingApp) = runtime.apps.setMessagingApp(app)

    fun setListenOnOpen(value: Boolean) = runtime.voiceSettings.update { it.copy(listenOnOpen = value) }

    fun setOpenInConversation(value: Boolean) = runtime.voiceSettings.update { it.copy(openInConversation = value) }
    fun setSpeakReplies(value: Boolean) = runtime.voiceSettings.update { it.copy(speakReplies = value) }

    fun setKeyboardListens(value: Boolean) = runtime.voiceSettings.update { it.copy(keyboardListensOnOpen = value) }

    fun downloadPack(pack: VoicePack) {
        if (!Storage.fits(pack.approxBytes, system.value.freeBytes)) {
            events.trySend(SettingsEvent.NotEnoughSpace(pack.approxBytes))
            return
        }
        ModelDownloadService.startPack(getApplication(), pack)
    }

    fun cancelPackDownload(pack: VoicePack) {
        ModelDownloadService.cancel(getApplication(), pack.id)
        Transfers.clear(pack.id)
    }

    fun usePack(pack: VoicePack) = runtime.voiceSettings.update { prefs ->
        when {
            pack.kind == PackKind.SPEECH_TO_TEXT -> prefs.copy(speechToText = pack)
            pack.language != null -> prefs.copy(voices = prefs.voices + (pack.language to pack))
            else -> prefs
        }
    }

    fun requestPackDelete(pack: VoicePack) {
        pendingPackDelete.value = pack
    }

    fun cancelPackDelete() {
        pendingPackDelete.value = null
    }

    fun confirmPackDelete() {
        val pack = pendingPackDelete.value ?: return
        pendingPackDelete.value = null
        VoicePacks.delete(pack)
        refresh()
    }

    fun setAccelerator(accelerator: Accelerator) = runtime.engine.setAccelerator(accelerator)

    fun setUnderstandImages(value: Boolean) = runtime.engine.setUnderstandImages(value)

    fun setWebSearch(value: Boolean) = runtime.tools.setWebSearch(value)

    fun setSaveHistory(value: Boolean) = runtime.history.setEnabled(value)

    fun setWakeWord(enabled: Boolean) {
        runtime.wakeWord.update { it.copy(enabled = enabled) }
        WakeWordService.syncWithSettings(getApplication())
    }

    fun setWakePhrase(phrase: WakePhrase) = runtime.wakeWord.update { it.copy(phrase = phrase) }

    fun setAppLanguage(tag: String) {
        getApplication<Application>().getSystemService(LocaleManager::class.java)?.applicationLocales =
            LocaleList.forLanguageTags(tag)
        appLanguage.value = tag
    }

    private fun readAppLanguage(): String =
        getApplication<Application>().getSystemService(LocaleManager::class.java)
            ?.applicationLocales?.toLanguageTags().orEmpty()

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}

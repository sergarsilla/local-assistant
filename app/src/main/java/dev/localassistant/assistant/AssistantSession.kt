package dev.localassistant.assistant

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.voice.VoiceInteractionSession.AssistState
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.localassistant.AssistantRuntime
import dev.localassistant.inAppLanguage
import dev.localassistant.llm.ChatSession
import dev.localassistant.voice.VoiceController
import dev.localassistant.wake.WakeWordService
import dev.localassistant.ui.MainActivity
import dev.localassistant.ui.navigation.Destination
import dev.localassistant.ui.panel.PanelRoute
import dev.localassistant.ui.theme.AssistantTheme
import kotlinx.coroutines.launch

/**
 * The session window is not an Activity, so it has to provide the owners Compose expects.
 */
class AssistantSession(context: Context) :
    VoiceInteractionSession(context),
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private var showRequestedAt = 0L
    private var closedByUser = false
    private var wasConversing = false
    private val mainHandler = Handler(Looper.getMainLooper())
    val screen = ScreenContext()
    private val chat = ChatSession(
        holder = AssistantRuntime.engine,
        scope = AssistantRuntime.scope,
        tools = AssistantRuntime.tools,
        history = AssistantRuntime.history,
    ).apply { screenFor = screen::attachmentFor }
    private val voice = VoiceController(
        context = context,
        chat = chat,
        holder = AssistantRuntime.speech,
        settings = AssistantRuntime.voiceSettings,
        scope = AssistantRuntime.scope,
    )

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onCreateContentView(): View {
        window.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(this)
            decor.setViewTreeSavedStateRegistryOwner(this)
            decor.setViewTreeViewModelStoreOwner(this)
        }
        return ComposeView(context.inAppLanguage()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(this@AssistantSession))
            setContent {
                AssistantTheme {
                    PanelRoute(chat = chat, voice = voice, screen = screen, onDismiss = ::close, onOpenApp = ::openApp)
                }
            }
        }
    }

    override fun onHandleAssist(state: AssistState) {
        super.onHandleAssist(state)
        if (state.isFocused) {
            screen.update(state.assistStructure)
            Log.i(AssistantService.TAG, "Screen text: ${screen.text.value?.length ?: 0} chars")
        }
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        super.onHandleScreenshot(screenshot)
        // Scaling and compressing takes a few tens of milliseconds; the panel does not wait for it.
        AssistantRuntime.scope.launch { screen.updateScreenshot(screenshot) }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        showRequestedAt = SystemClock.elapsedRealtime()
        closedByUser = false
        super.onShow(args, showFlags)
        args?.getLong(AssistantService.EXTRA_CONVERSATION_ID, NO_CONVERSATION)
            ?.takeIf { it != NO_CONVERSATION }
            ?.let(chat::resume)
        val byWakeWord = args?.getBoolean(AssistantService.EXTRA_WAKE_WORD, false) == true
        // The panel needs the microphone; the wake word spotter lets go of it until the panel closes.
        AssistantRuntime.wakeWord.setPaused(true)
        AssistantRuntime.engine.keepLoaded()
        WakeWordService.syncWithSettings(context)
        // Loading the model and the voices saturates every core for over a second. Started here
        // they compete with the panel's own first frames, so they wait until it is on screen:
        // the user is still reading it, and nothing they can do needs the model this soon.
        val returning = args?.getBoolean(AssistantService.EXTRA_RETURNING, false) == true
        val voicePrefs = AssistantRuntime.voiceSettings.state.value
        // A conversation carries on after the panel stepped aside for an app; a new panel only
        // opens in one when the user asked for that in Settings.
        val converse = if (returning) wasConversing else voicePrefs.openInConversation
        wasConversing = false
        val willListen = converse || (!returning && (byWakeWord || voicePrefs.listenOnOpen))
        afterFirstFrame {
            settleWindow()
            // The first time a process shows the panel the window is still being set up and what
            // it was just told is lost, although reading it back says otherwise.
            mainHandler.postDelayed(::settleWindow, SETTLE_AGAIN_MS)
            AssistantRuntime.engine.preload(ChatSession.FORM, chat::preface)
            voice.preload(imminent = willListen)
        }
        // Sending the user to another app means getting out of their way; a timer does not.
        AssistantRuntime.tools.activityStarter = { intent, leavesPanel ->
            startAssistantActivity(intent)
            // Tools run on the model's thread; the session is only touched on the main one.
            if (leavesPanel) mainHandler.post { hide() }
        }
        AssistantRuntime.tools.hidePanel = { mainHandler.post { hide() } }
        AssistantRuntime.tools.releasePanel = { mainHandler.post { release() } }
        AssistantRuntime.tools.onPanelShown()
        if (converse) voice.startConversation() else if (willListen) voice.startListening()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        Log.i(AssistantService.TAG, "Session shown, flags=$showFlags")
        logFirstFrame()
    }

    override fun onHide() {
        super.onHide()
        AssistantRuntime.tools.activityStarter = null
        AssistantRuntime.tools.hidePanel = null
        AssistantRuntime.tools.onPanelHidden()
        if (!closedByUser && AssistantRuntime.tools.panelAway) {
            // A tool moved the panel out of the way to use the app below; the turn goes on.
            wasConversing = voice.conversation.value
            voice.stopListening()
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
            return
        }
        release()
    }

    /** Everything closing the panel lets go of, also when a panel moved aside is not coming back. */
    private fun release() {
        // A message left unconfirmed must not be waiting, armed, the next time the panel opens.
        AssistantRuntime.tools.discardPendingAction()
        screen.clear()
        chat.stop()
        voice.onHide()
        AssistantRuntime.engine.scheduleRelease()
        AssistantRuntime.wakeWord.setPaused(false)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onDestroy() {
        voice.close()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        store.clear()
        super.onDestroy()
    }

    override fun onBackPressed() {
        closedByUser = true
        super.onBackPressed()
    }

    private fun close() {
        closedByUser = true
        hide()
    }

    private fun openApp(destination: Destination) {
        startAssistantActivity(MainActivity.intent(context, destination))
        hide()
    }

    private companion object {
        const val NO_CONVERSATION = -1L
        const val SETTLE_AGAIN_MS = 400L
    }

    /** Runs [work] on the main thread once the panel has actually been drawn, and only once. */
    /**
     * The panel moves itself out of the keyboard's way, so the system must not do it as well: it
     * pans this window by the keyboard's height, and together the sheet went to the top of the
     * screen with an empty band where it should have been. The mode only reaches a window that
     * is already on screen through the window manager; set any earlier, the system replaces it.
     */
    private fun settleWindow() {
        val panel = window.window ?: return
        val decor = panel.decorView
        if (!decor.isAttachedToWindow) return
        val attributes = panel.attributes
        attributes.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        // Session windows also come with a translucent gesture bar, whose dark band cuts the light
        // off at its brightest.
        @Suppress("DEPRECATION")
        attributes.flags = attributes.flags and WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION.inv()
        runCatching { panel.windowManager.updateViewLayout(decor, attributes) }
            .onFailure { Log.w(AssistantService.TAG, "Could not set the panel's keyboard mode", it) }
    }

    private fun afterFirstFrame(work: () -> Unit) {
        val decor = window.window?.decorView ?: return work()
        decor.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            private var done = false

            override fun onDraw() {
                if (done) return
                done = true
                decor.post {
                    decor.viewTreeObserver.removeOnDrawListener(this)
                    work()
                }
            }
        })
    }

    private fun logFirstFrame() = afterFirstFrame {
        Log.i(AssistantService.TAG, "Panel first frame after ${SystemClock.elapsedRealtime() - showRequestedAt}ms")
    }
}

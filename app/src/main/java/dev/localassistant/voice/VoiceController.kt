package dev.localassistant.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import dev.localassistant.llm.ChatSession
import dev.localassistant.llm.ReplyListener
import dev.localassistant.loggable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface VoiceState {
    data object Idle : VoiceState
    data object NeedsPermission : VoiceState
    data object NeedsModel : VoiceState
    data object Preparing : VoiceState
    data class Listening(val level: Float, val hearingSpeech: Boolean) : VoiceState
    data object Transcribing : VoiceState
}

/**
 * Drives one assistant session's voice loop: listen, transcribe, send to the chat and, when the
 * question was spoken, speak the reply. Speaking again or tapping interrupts the voice.
 */
class VoiceController(
    private val context: Context,
    private val chat: ChatSession,
    private val holder: SpeechHolder,
    private val settings: VoiceSettings,
    private val scope: CoroutineScope,
) {
    private val microphone = Microphone(context)
    private val focus = AudioFocus(context)

    private val captures get() = dev.localassistant.AssistantRuntime.captures
    val speaker = Speaker(context, scope, focus) { language -> settings.state.value.voiceFor(language) }
    private var listenJob: Job? = null
    private val captureReset = CaptureReset()


    private val _state = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    private val _conversation = MutableStateFlow(false)

    /** True while the assistant keeps the microphone open between turns, like a phone call. */
    val conversation: StateFlow<Boolean> = _conversation.asStateFlow()

    private val _muted = MutableStateFlow(false)

    /** True while a conversation goes on with the microphone really closed. */
    val muted: StateFlow<Boolean> = _muted.asStateFlow()

    val language: String get() = settings.state.value.language

    fun setLanguage(language: String) = settings.update { it.copy(language = language) }

    /** Called when the panel opens: gets the recognizer ready before the user speaks. */
    /**
     * Gets the voice ready, but only when the user is about to use it. The recogniser is 670 MB
     * and a voice up to 190 MB, against the 3.1 GiB Android lets this app hold in total, so a
     * session where the user only types would otherwise spend a third of the budget on models it
     * never touches, and the language model pays for it.
     *
     * [imminent] is true when the panel is already opening the microphone. When it is false the
     * recogniser waits until the microphone is actually tapped, which costs a few seconds once.
     */
    fun preload(imminent: Boolean) {
        val prefs = settings.state.value
        if (imminent) prefs.activeSpeechToText?.let(holder::preload)
        if (imminent && prefs.speakReplies) speaker.preload(prefs.language)
    }

    fun toggleListening() = if (listenJob?.isActive == true) stopListening() else startListening()

    fun startListening() {
        speaker.stop()
        chat.stop()
        val pack = readyPack() ?: return
        val prefs = settings.state.value
        listenJob?.cancel()
        // Music loud enough to enjoy is loud enough to spoil the recording, so it is quietened
        // for as long as the microphone is open, not only while the reply is spoken.
        focus.hold()
        listenJob = scope.launch {
            _state.value = VoiceState.Preparing
            try {
                // Load the recognizer while already recording, so the first words are not lost.
                val stt = scope.launch { runCatching { holder.acquire(pack) } }
                var utterance: ListenEvent.Utterance? = null
                microphone.listen().collect { event ->
                    when (event) {
                        is ListenEvent.Level -> _state.value = VoiceState.Listening(
                            level = event.rms,
                            hearingSpeech = (state.value as? VoiceState.Listening)?.hearingSpeech == true,
                        )
                        ListenEvent.SpeechStarted -> _state.value = VoiceState.Listening(0f, hearingSpeech = true)
                        is ListenEvent.Utterance -> utterance = event
                        ListenEvent.NoSpeech -> Unit
                    }
                }
                val captured = utterance ?: return@launch
                if (captured.samples.size / 16 < MIN_UTTERANCE_MS || captured.peakLevel < MIN_UTTERANCE_LEVEL) {
                    Log.i(TAG, "Ignored a short or quiet utterance")
                    return@launch
                }
                _state.value = VoiceState.Transcribing
                stt.join()
                val started = System.currentTimeMillis()
                captures?.save(captured.samples)
                val text = holder.transcribe(pack, captured.samples, prefs.language)
                Log.i(TAG, "Heard ${loggable(text)} in ${System.currentTimeMillis() - started}ms")
                if (text.isNotBlank()) chat.send(text, spokenReplyListener())
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Listening failed", e)
            } finally {
                if (_state.value !is VoiceState.NeedsPermission && _state.value !is VoiceState.NeedsModel) {
                    _state.value = VoiceState.Idle
                }
                // The turn is over however it ended, so the recogniser's 670 MB go back to the
                // language model, which is about to answer and has the same budget to live in.
                // Conversation mode keeps it: it listens again the moment the reply ends.
                if (!_conversation.value) holder.scheduleRelease(HANDOVER_DELAY_MS)
            }
        }
        // The hold belongs to this job however it ends. A reply it started may still be
        // speaking, and that one holds its own.
        listenJob?.invokeOnCompletion { focus.release() }
    }

    fun toggleConversation() {
        val on = !_conversation.value
        if (on) startConversation() else stopConversation()
    }

    /**
     * Keeps listening between turns. Both capture and playback run on the voice communication
     * path with echo cancellation, which is what lets the microphone stay open while the
     * assistant talks without hearing itself.
     */
    fun startConversation() {
        val pack = readyPack() ?: return
        stopListening()
        _conversation.value = true
        _muted.value = false
        val prefs = settings.state.value
        val gate = ConversationGate(prefs.language).apply { turnEnded(SystemClock.elapsedRealtime()) }
        listenJob = scope.launch {
            try {
                holder.preload(pack)
                // When the voice stops, whatever the microphone was recording is the assistant's
                // own voice, so that audio is thrown away before listening for the next turn.
                launch {
                    speaker.audible.collect { audible ->
                        if (!audible) {
                            captureReset.request()
                            gate.turnEnded(SystemClock.elapsedRealtime())
                        }
                    }
                }
                // The call path would cancel the echo, but it also cuts everything above 4 kHz and
                // ramps its gain slowly, which wrecks recognition. Wideband capture wins; the reply
                // is interrupted by tapping instead.
                microphone.listen(continuous = true, reset = captureReset).collect { event ->
                    when (event) {
                        is ListenEvent.Level -> if (!speaker.audible.value) {
                            _state.value = VoiceState.Listening(event.rms, hearingSpeech = false)
                        }
                        ListenEvent.SpeechStarted ->
                            if (!speaker.audible.value) _state.value = VoiceState.Listening(0f, hearingSpeech = true)
                        is ListenEvent.Utterance -> handle(event, pack, prefs, gate)
                        ListenEvent.NoSpeech -> Log.i(TAG, "Conversation ended after a long silence")
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Conversation failed", e)
            } finally {
                // Only when it ended by itself: stopped, muted or restarted, someone else is in charge.
                if (listenJob !== coroutineContext[Job]) return@launch
                _conversation.value = false
                if (_state.value !is VoiceState.NeedsPermission && _state.value !is VoiceState.NeedsModel) {
                    _state.value = VoiceState.Idle
                }
            }
        }
    }

    /** Closes the microphone without ending the conversation, or opens it again. */
    fun toggleMute() {
        if (!_conversation.value) return
        if (_muted.value) return startConversation()
        listenJob.also { listenJob = null }?.cancel()
        _muted.value = true
        _state.value = VoiceState.Idle
    }

    fun stopConversation() {
        _conversation.value = false
        stopListening()
        speaker.stop()
    }

    /** Sends a typed question but answers it out loud, as if it had been spoken. */
    fun ask(text: String) = chat.send(text, spokenReplyListener())

    /** Reports on a confirmed card out loud when the conversation is being held out loud. */
    fun replyListenerForCard(): ReplyListener? = if (_conversation.value) spokenReplyListener() else null

    private suspend fun handle(utterance: ListenEvent.Utterance, pack: VoicePack, prefs: VoicePreferences, gate: ConversationGate) {
        val startedAt = SystemClock.elapsedRealtime() - utterance.samples.size / 16 - Microphone.END_SILENCE_MS
        // Only audio recorded while the voice was coming out is its echo; what the user says while
        // the answer is still being worked out is a correction or an addition, and is sent on.
        if (speaker.audible.value) {
            Log.i(TAG, "Dropped audio captured while speaking")
            return
        }
        val durationMs = utterance.samples.size / 16
        if (durationMs < MIN_UTTERANCE_MS || utterance.peakLevel < MIN_UTTERANCE_LEVEL) {
            Log.i(TAG, "Ignored ${durationMs}ms at level ${utterance.peakLevel}")
            return
        }
        captures?.save(utterance.samples)
        _state.value = VoiceState.Transcribing
        val text = holder.transcribe(pack, utterance.samples, prefs.language)
        Log.i(TAG, "Heard ${loggable(text)} (${durationMs}ms, peak=${utterance.peakLevel})")
        if (text.isBlank() || echoes(text)) {
            // Last safety net: if the words repeat the reply, the cancellation let an echo through.
            if (text.isNotBlank()) Log.i(TAG, "Discarded as echo of the reply")
            _state.value = VoiceState.Listening(0f, hearingSpeech = false)
            return
        }
        when (gate.judge(text, startedAt)) {
            ConversationGate.Verdict.ACCEPT -> Unit
            ConversationGate.Verdict.IGNORE -> {
                Log.i(TAG, "Ignored: not said to the assistant")
                _state.value = VoiceState.Listening(0f, hearingSpeech = false)
                return
            }
            ConversationGate.Verdict.CLOSE -> {
                Log.i(TAG, "Conversation closed: only background talk")
                stopListening()
                return
            }
        }
        speaker.stop()
        // send() stops the answer in progress and waits for it, so the new question is never lost.
        chat.send(text, spokenReplyListener())
    }

    /** True when the words mostly repeat what the assistant just said. */
    private fun echoes(text: String): Boolean {
        val spoken = speaker.spokenSoFar.lowercase().split(WORDS).filter { it.length > 3 }.toSet()
        val heard = text.lowercase().split(WORDS).filter { it.length > 3 }
        if (heard.isEmpty() || spoken.isEmpty()) return false
        return heard.count { it in spoken }.toFloat() / heard.size >= ECHO_WORD_RATIO
    }

    /** The recognizer to listen with, or null (and a state saying why) when voice cannot work yet. */
    private fun readyPack(): VoicePack? {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _state.value = VoiceState.NeedsPermission
            return null
        }
        return settings.state.value.activeSpeechToText ?: run {
            _state.value = VoiceState.NeedsModel
            null
        }
    }

    fun stopListening() {
        listenJob?.cancel()
        listenJob = null
        _conversation.value = false
        _muted.value = false
        _state.value = VoiceState.Idle
    }

    fun onHide() {
        stopConversation()
        stopListening()
        speaker.stop()
        holder.scheduleRelease()
    }

    fun close() {
        onHide()
        speaker.close()
        focus.releaseAll()
    }

    private fun spokenReplyListener(): ReplyListener? {
        val prefs = settings.state.value
        if (!prefs.speakReplies || !speaker.canSpeak(prefs.language)) return null
        val reply = speaker.begin(prefs.language)
        return object : ReplyListener {
            override fun onChunk(text: String) = speaker.append(text, reply)
            override fun onEnd() = speaker.finish(reply)
        }
    }

    private companion object {
        /** Long enough that tapping the microphone straight again does not reload it. */
        const val HANDOVER_DELAY_MS = 2_000L

        const val TAG = "VoiceController"
        const val MIN_UTTERANCE_MS = 400
        const val MIN_UTTERANCE_LEVEL = 0.01f
        // Measured on a Pixel 10: speech into the phone peaks around 0.035, the assistant's own echo
        // reaches 0.024 while it talks and drops below 0.008 once playback pauses.
        const val ECHO_WORD_RATIO = 0.5f
        val WORDS = Regex("[^\\p{L}]+")
    }
}

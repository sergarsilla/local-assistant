package dev.localassistant.llm

import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LiteRtLmJniException
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool
import dev.localassistant.loggable
import dev.localassistant.tools.AssistantTool
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** `.litertlm` models through LiteRT-LM, on the GPU when the phone allows it and on the CPU otherwise. */
class LiteRtEngine private constructor(
    private val engine: Engine,
    override val backendName: String,
    override val supportsImages: Boolean,
    private val contextSize: Int,
) : LlmEngine {

    override val supportsTools = true

    private var conversation: Conversation? = null
    private var conversationTools: List<AssistantTool> = emptyList()

    /** Tells the reply being streamed that a tool ran inside it. */
    @Volatile
    private var onToolRan: (() -> Unit)? = null

    /** Messages the live conversation already holds; null when it must be rebuilt. */
    private var conversationHistory: List<ChatMessage>? = null

    override suspend fun prepare(messages: List<ChatMessage>, tools: List<AssistantTool>) {
        withContext(Dispatchers.IO) {
            val started = SystemClock.elapsedRealtime()
            conversationFor(messages, tools, prefill = true)
            Log.i(TAG, "Prepared the preface in ${SystemClock.elapsedRealtime() - started}ms")
        }
    }

    /**
     * A conversation of its own for the form, beside the user's. It reads several sentences before
     * it is started afresh: going through the instructions again takes seconds.
     */
    private var formConversation: Pair<Form, Conversation>? = null
    private var formUses = 0

    override suspend fun prepareForm(form: Form) {
        withContext(Dispatchers.IO) { formConversationFor(form) }
    }

    private fun formConversationFor(form: Form): Conversation {
        formConversation?.takeIf { it.first == form }?.let { return it.second }
        closeForm()
        formUses = 0
        val started = SystemClock.elapsedRealtime()
        return engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(form.instructions),
                // The likeliest answer every time: this is reading, not writing.
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                prefillPrefaceOnInit = true,
                enableResponseFormat = true,
            ),
        ).also {
            formConversation = form to it
            Log.i(TAG, "Prepared the form in ${SystemClock.elapsedRealtime() - started}ms")
        }
    }

    override suspend fun fill(form: Form, text: String): String? = withContext(Dispatchers.IO) {
        val started = SystemClock.elapsedRealtime()
        try {
            val filled = formConversationFor(form)
                .sendMessage(text, responseFormat = ResponseFormat.json(form.schema), maxOutputToken = MAX_FORM_TOKENS)
                .toString()
            Log.i(TAG, "Filled the form in ${SystemClock.elapsedRealtime() - started}ms: ${loggable(filled)}")
            filled
        } catch (e: LiteRtLmJniException) {
            Log.w(TAG, "The form could not be filled", e)
            closeForm()
            null
        } finally {
            if (++formUses >= MAX_FORM_USES) closeForm()
        }
    }

    private fun closeForm() {
        formConversation?.let { (_, spent) -> runCatching { spent.close() } }
        formConversation = null
    }

    override fun contextFill(): Float? =
        conversation?.let { runCatching { it.getTokenCount().toFloat() / contextSize }.getOrNull() }

    override fun generate(
        messages: List<ChatMessage>,
        tools: List<AssistantTool>,
        maxTokens: Int,
    ): Flow<GenerationEvent> = flow {
        val prior = messages.dropLast(1)
        val prompt = messages.last()
        require(prompt.role == Role.USER) { "The last message must come from the user" }
        val active = conversationFor(prior, tools, prefill = false)

        val started = SystemClock.elapsedRealtime()
        var firstChunkAt = 0L
        var chunks = 0
        val reply = StringBuilder()
        var completed = false
        // The callback API is used instead of the Flow one because only the callback says when a
        // cancelled turn has really stopped; closing the conversation before that crashes natively.
        val text = Channel<String>(Channel.UNLIMITED)
        val stopped = CompletableDeferred<Unit>()
        onToolRan = { text.trySend(TOOL_RAN) }
        active.sendMessageAsync(
            userMessage(prompt),
            object : MessageCallback {
                override fun onMessage(message: Message) {
                    text.trySend(message.toString())
                }

                override fun onDone() {
                    text.close()
                    stopped.complete(Unit)
                }

                override fun onError(throwable: Throwable) {
                    text.close(throwable)
                    stopped.complete(Unit)
                }
            },
            maxOutputToken = maxTokens,
        )
        try {
            for (chunk in text) {
                if (chunk === TOOL_RAN) {
                    reply.clear()
                    emit(GenerationEvent.ToolRan)
                    continue
                }
                if (chunk.isEmpty()) continue
                if (firstChunkAt == 0L) firstChunkAt = SystemClock.elapsedRealtime()
                chunks++
                reply.append(chunk)
                emit(GenerationEvent.Text(chunk))
            }
            completed = true
        } finally {
            onToolRan = null
            if (completed) {
                conversationHistory = (messages + ChatMessage(Role.ASSISTANT, reply.toString())).withoutImages()
            } else {
                // LiteRT-LM cannot roll back a cancelled turn, so the next call rebuilds the conversation.
                conversationHistory = null
                runCatching { active.cancelProcess() }
                withContext(NonCancellable) {
                    if (withTimeoutOrNull(CANCEL_WAIT_MS) { stopped.await() } == null) {
                        Log.w(TAG, "The cancelled turn did not stop within ${CANCEL_WAIT_MS}ms")
                    }
                }
            }
        }
        val end = SystemClock.elapsedRealtime()
        emit(
            GenerationEvent.Finished(
                GenerationStats(
                    promptTokens = 0,
                    prefillMillis = if (firstChunkAt > 0) firstChunkAt - started else 0,
                    generatedTokens = chunks,
                    generateMillis = if (firstChunkAt > 0) end - firstChunkAt else 0,
                ),
            ),
        )
    }.catch { e ->
        // LiteRT-LM reports a full context window as a generic error, only told apart by its text.
        if (!isContextOverflow(e.message)) throw e
        Log.w(TAG, "Context window full: ${e.message}")
        throw ContextOverflowException()
    }.flowOn(Dispatchers.IO)

    private fun userMessage(message: ChatMessage): Message {
        val image = message.image?.takeIf { supportsImages } ?: return Message.user(message.text)
        return Message.user(Contents.of(Content.ImageBytes(image), Content.Text(message.text)))
    }

    private fun conversationFor(prior: List<ChatMessage>, tools: List<AssistantTool>, prefill: Boolean): Conversation {
        // Images are left out of the comparison: callers only re-send the latest one, while the
        // live conversation still holds the earlier ones.
        conversation?.takeIf { conversationHistory == prior.withoutImages() && conversationTools == tools }?.let { return it }
        conversation?.let { runCatching { it.close() } }
        conversation = null
        val system = prior.firstOrNull { it.role == Role.SYSTEM }?.text
        val initial = prior.filter { it.role == Role.USER || it.role == Role.ASSISTANT }.map {
            if (it.role == Role.USER) Message.user(it.text) else Message.model(it.text)
        }
        return engine.createConversation(
            ConversationConfig(
                systemInstruction = system?.let { Contents.of(it) },
                initialMessages = initial,
                samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
                // Runs the system prompt and tool definitions through the model right away.
                prefillPrefaceOnInit = prefill,
                tools = tools.map { assistantTool ->
                    tool(
                        object : OpenApiTool {
                            override fun getToolDescriptionJsonString() = assistantTool.describe()

                            override fun execute(paramsJsonString: String) =
                                assistantTool.run(JSONObject(paramsJsonString)).also {
                                    onToolRan?.invoke()
                                    Log.i(TAG, "Tool ${assistantTool.name}(${loggable(paramsJsonString)}) -> ${loggable(it.take(120))}")
                                }
                        },
                    )
                },
            ),
        ).also {
            conversation = it
            conversationHistory = prior.withoutImages()
            conversationTools = tools
        }
    }

    private fun List<ChatMessage>.withoutImages() = map { if (it.image == null) it else it.copy(image = null) }

    override fun close() {
        closeForm()
        conversation?.let { runCatching { it.close() } }
        conversation = null
        engine.close()
    }

    companion object {
        private const val TAG = "LiteRtEngine"
        private const val MAX_FORM_USES = 10
        private const val MAX_FORM_TOKENS = 160
        private const val CANCEL_WAIT_MS = 3_000L

        /** Compared by identity, so no text the model writes can be mistaken for it. */
        private val TOOL_RAN = String(charArrayOf('\u0000'))

        private val OVERFLOW_MESSAGES = listOf(
            "input token ids are too long",
            "max number of tokens reached",
            "maximum number of tokens",
            "maximum kv-cache size reached",
            "maximum cache length",
            "exceeds max sequence length",
            "exceeds available state entries",
            "maxnumtokensreached",
        )

        internal fun isContextOverflow(message: String?): Boolean {
            val text = message?.lowercase() ?: return false
            return OVERFLOW_MESSAGES.any { it in text }
        }

        /**
         * Loads on [backend]; the caller decides what to fall back to when that fails. A
         * [visionBackend] also loads the image encoder, which only multimodal models have.
         */
        fun load(model: File, cacheDir: File, backend: Backend, contextSize: Int, visionBackend: Backend?): LiteRtEngine {
            val engine = Engine(
                EngineConfig(
                    modelPath = model.path,
                    backend = backend,
                    visionBackend = visionBackend,
                    maxNumTokens = contextSize,
                    maxNumImages = if (visionBackend != null) 1 else null,
                    cacheDir = cacheDir.path,
                ),
            )
            try {
                engine.initialize()
            } catch (e: Throwable) {
                runCatching { engine.close() }
                throw e
            }
            return LiteRtEngine(engine, backend.name, supportsImages = visionBackend != null, contextSize = contextSize)
        }
    }
}

package dev.localassistant.ui.panel

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localassistant.R
import dev.localassistant.llm.ChatError
import dev.localassistant.llm.ContextState
import dev.localassistant.llm.EngineState
import dev.localassistant.tools.ActionKind
import dev.localassistant.tools.PendingAction
import dev.localassistant.tools.ToolActivity
import dev.localassistant.ui.components.ChatMessageList
import dev.localassistant.ui.components.VoiceGlow
import dev.localassistant.ui.components.VoiceMode
import dev.localassistant.ui.components.displayModelName
import dev.localassistant.ui.theme.AssistantIcons
import dev.localassistant.ui.theme.LargeTouch
import dev.localassistant.ui.theme.Spacing
import dev.localassistant.voice.VoiceState
import java.util.Locale

/**
 * The assistant as a sheet over whatever app is open, laid out to be used at a glance and with
 * a thumb. Tapping outside dismisses the sheet; tapping inside only silences the voice, so a
 * stray touch never loses the conversation. A live conversation takes the whole screen instead.
 * [startTyping] opens it with the keyboard; [level] is how loud whoever is talking is right now.
 */
@Composable
fun PanelScreen(state: PanelUiState, actions: PanelActions, startTyping: Boolean = false, level: () -> Float = { 0f }) {
    var typing by rememberSaveable { mutableStateOf(startTyping) }
    VoiceHaptics(state.voiceMode)
    if (state.conversationMode) {
        LiveScreen(state, actions, level, onType = { typing = true })
        return
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.32f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = actions::dismiss)
            .statusBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                // A sheet the width of a tablet puts the conversation out of a thumb's reach.
                .widthIn(max = MAX_SHEET_WIDTH)
                .fillMaxWidth()
                .imePadding()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    if (state.speaking) actions.stopSpeaking()
                },
            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Box {
                VoiceGlow(state.voiceMode, level, crest = SHEET_CREST, modifier = Modifier.matchParentSize())
                Column(
                    Modifier
                        .navigationBarsPadding()
                        .padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l)
                        .animateContentSize(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    DragHandle()
                    PanelHeader(state, actions)
                    if (state.isEmpty) {
                        Greeting(state.suggestions, onSuggestion = actions::send)
                    } else {
                        // The conversation gives way first when the keyboard leaves little room, so the
                        // composer being typed into never ends up off screen.
                        Conversation(state, actions, Modifier.weight(1f, fill = false))
                    }
                    PanelNotices(state, actions)
                    Composer(state, actions, typing, onTyping = { typing = it })
                }
            }
        }
    }
}

/** Whatever needs the user before the conversation can go on: a decision, a failure or a missing permission. */
@Composable
internal fun PanelNotices(state: PanelUiState, actions: PanelActions) {
    state.pendingAction?.let { PendingActionCard(it, actions) }
    ErrorCard(state.error, onOpenModels = actions::openModels)
    if (state.error == null && !state.generating && state.context.nearlyFull) {
        ContextCard(state.context, onNewConversation = actions::newConversation)
    }
    VoiceSetupCard(state.voice, onOpenSettings = actions::openVoiceSettings)
}

@Composable
private fun DragHandle() {
    Box(Modifier.fillMaxWidth().padding(top = Spacing.s), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(width = 32.dp, height = 4.dp)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), CircleShape),
        )
    }
}

/** Only what the sheet itself needs; spaced so "new" and "close" are not mistaken for each other. */
@Composable
private fun PanelHeader(state: PanelUiState, actions: PanelActions) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        EngineBadge(state.engine, Modifier.weight(1f))
        LanguageButton(state.language, actions::switchLanguage)
        if (state.messages.isNotEmpty()) {
            IconButton(onClick = actions::newConversation) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.panel_new_conversation))
            }
        }
        IconButton(onClick = actions::dismiss) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.panel_close))
        }
    }
}

/** The model is only worth naming while it keeps the user waiting or cannot be used. */
@Composable
private fun EngineBadge(engine: EngineState, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        when (engine) {
            is EngineState.Loading -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else -> Icon(
                AssistantIcons.Sparkle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
        val label = when (engine) {
            is EngineState.Loading -> stringResource(R.string.panel_loading_model, displayModelName(engine.model))
            is EngineState.Failed -> stringResource(R.string.panel_model_failed, displayModelName(engine.model))
            EngineState.NoModel -> stringResource(R.string.panel_no_model_short)
            is EngineState.Ready, EngineState.Idle -> return@Row
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LanguageButton(language: String, onClick: () -> Unit) {
    val name = languageName(language)
    TextButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = name }) {
        Icon(AssistantIcons.Translate, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(language.uppercase(Locale.ROOT), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = Spacing.s))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Greeting(suggestions: List<Suggestion>, onSuggestion: (String) -> Unit) {
    Column(Modifier.padding(bottom = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xl)) {
        Text(stringResource(R.string.panel_greeting), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Medium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            suggestions.forEach { suggestion ->
                Surface(
                    onClick = { onSuggestion(suggestion.prompt) },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(
                        Modifier.height(ChipHeight).padding(start = Spacing.l, end = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    ) {
                        Icon(suggestion.icon, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(suggestion.label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun Conversation(state: PanelUiState, actions: PanelActions, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    val last = state.messages.lastOrNull()
    // Follows the reply as it grows, including every new chunk of the last message.
    LaunchedEffect(state.messages.size, last?.text?.length) {
        if (state.messages.isNotEmpty()) listState.scrollToItem(state.messages.lastIndex, Int.MAX_VALUE)
    }
    ChatMessageList(
        messages = state.messages,
        state = listState,
        copyLabel = stringResource(R.string.panel_copy),
        onCopy = actions::copy,
        modifier = modifier.fillMaxWidth().heightIn(max = 400.dp),
        copyLastOnly = true,
    )
}

@Composable
private fun toolLabel(activity: ToolActivity): String {
    val res = when (activity.name) {
        "web_search" -> R.string.panel_tool_web_search
        "read_web_page" -> R.string.panel_tool_read_web_page
        "open_app" -> R.string.panel_tool_open_app
        "open_maps" -> R.string.panel_tool_maps
        "send_message" -> R.string.panel_tool_message
        "call_contact" -> R.string.panel_tool_call
        "search_site" -> R.string.panel_tool_site_search
        "open_link" -> R.string.panel_tool_open_link
        "read_app" -> R.string.panel_tool_read_app
        "use_app" -> R.string.panel_tool_use_app
        else -> return activity.name
    }
    return stringResource(res, activity.summary)
}

/** The one decision in the panel with consequences, so it gets the largest type and buttons. */
@Composable
private fun PendingActionCard(action: PendingAction, actions: PanelActions) {
    val (icon, title) = when (action.kind) {
        ActionKind.MESSAGE -> Icons.Filled.Email to stringResource(R.string.panel_action_message_title)
        ActionKind.CALENDAR_EVENT -> Icons.Filled.DateRange to stringResource(R.string.panel_action_event_title)
        ActionKind.SCHEDULE -> Icons.Filled.DateRange to stringResource(R.string.panel_action_schedule_title)
        ActionKind.OPEN -> AssistantIcons.Smartphone to stringResource(R.string.panel_action_open_title)
        ActionKind.SEND -> Icons.AutoMirrored.Filled.Send to stringResource(R.string.panel_action_send_title)
        ActionKind.DELETE -> Icons.Filled.Delete to stringResource(R.string.panel_action_delete_title)
        ActionKind.PAY -> Icons.Filled.ShoppingCart to stringResource(R.string.panel_action_pay_title)
        ActionKind.CONFIRM -> Icons.Filled.Warning to stringResource(R.string.panel_action_confirm_title)
    }
    val scheme = MaterialTheme.colorScheme
    // What it is first and large, then when or to whom: the tools join them with a dot.
    val parts = action.detail.split(" · ", limit = 2)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Box(Modifier.size(40.dp).background(scheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(22.dp))
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(parts.first(), style = MaterialTheme.typography.headlineSmall)
                parts.getOrNull(1)?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                OutlinedButton(
                    onClick = actions::discardAction,
                    modifier = Modifier.weight(1f).height(LargeTouch),
                    border = BorderStroke(1.dp, scheme.onPrimaryContainer),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.onPrimaryContainer),
                ) { Text(stringResource(R.string.panel_action_discard), style = MaterialTheme.typography.titleMedium) }
                Button(
                    onClick = actions::confirmAction,
                    modifier = Modifier.weight(1f).height(LargeTouch),
                ) { Text(stringResource(R.string.panel_action_confirm), style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

@Composable
private fun ErrorCard(error: ChatError?, onOpenModels: () -> Unit) {
    error ?: return
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(Spacing.l),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            val text = when (error) {
                ChatError.NoModel -> stringResource(R.string.panel_no_model)
                ChatError.TooLong -> stringResource(R.string.panel_context_too_long)
                is ChatError.Failure -> stringResource(R.string.panel_error, error.message)
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
            if (error == ChatError.NoModel) {
                FilledTonalButton(onClick = onOpenModels) { Text(stringResource(R.string.panel_open_models)) }
            }
        }
    }
}

/**
 * Says the conversation is filling up before the model starts forgetting its beginning. One line,
 * because the full card left too little room for the chat it was warning about.
 */
@Composable
private fun ContextCard(context: ContextState, onNewConversation: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Text(
            stringResource(if (context.forgotten) R.string.panel_context_forgotten else R.string.panel_context_full),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onNewConversation) { Text(stringResource(R.string.panel_context_new)) }
    }
}

@Composable
private fun VoiceSetupCard(voice: VoiceState, onOpenSettings: () -> Unit) {
    val text = when (voice) {
        VoiceState.NeedsPermission -> R.string.panel_needs_mic
        VoiceState.NeedsModel -> R.string.panel_needs_voice_model
        else -> return
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(Spacing.l), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(onClick = onOpenSettings) { Text(stringResource(R.string.panel_open_voice_setup)) }
        }
    }
}

/** A language's own name for itself, which is how people look for it. */
private fun languageName(tag: String): String {
    val locale = Locale.forLanguageTag(tag)
    return locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
}

/**
 * One bar for every way in: write in it, talk to it once, or start a live conversation. While
 * something is going on the bar gives its place to what that is and a button to stop it.
 */
@Composable
private fun Composer(state: PanelUiState, actions: PanelActions, typing: Boolean, onTyping: (Boolean) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val busy = state.voiceMode != VoiceMode.IDLE
    if (busy) {
        ActivityBar(state, actions)
        if (!typing) return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Surface(
            onClick = { onTyping(true) },
            enabled = !typing,
            shape = RoundedCornerShape(BarHeight / 2),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.weight(1f).heightIn(min = BarHeight),
        ) {
            Row(Modifier.padding(horizontal = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                if (state.screenAvailable) ScreenToggle(state.screenAttached, actions::toggleScreen)
                Box(Modifier.weight(1f).padding(start = Spacing.m), contentAlignment = Alignment.CenterStart) {
                    if (typing) {
                        InputField(input, onInput = { input = it }, onSubmit = {
                            if (input.isNotBlank()) actions.send(input)
                            input = ""
                        })
                    }
                    if (input.isEmpty()) Hint()
                }
                if (input.isNotBlank()) {
                    FilledIconButton(onClick = {
                        actions.send(input)
                        input = ""
                    }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.panel_send))
                    }
                } else {
                    IconButton(onClick = {
                        onTyping(false)
                        actions.toggleListening()
                    }, modifier = Modifier.size(48.dp)) {
                        Icon(AssistantIcons.Mic, contentDescription = stringResource(R.string.panel_listen), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        if (!busy) {
            FilledIconButton(onClick = {
                onTyping(false)
                actions.toggleConversationMode()
            }, modifier = Modifier.size(BarHeight)) {
                Icon(AssistantIcons.GraphicEq, contentDescription = stringResource(R.string.panel_conversation), modifier = Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun Hint() = Text(
    stringResource(R.string.panel_hint),
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
)

@Composable
private fun InputField(input: String, onInput: (String) -> Unit, onSubmit: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val hint = stringResource(R.string.panel_hint)
    BasicTextField(
        value = input,
        onValueChange = onInput,
        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.l).focusRequester(focus).semantics { contentDescription = hint },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        maxLines = 5,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onSubmit() }),
    )
}

@Composable
private fun ScreenToggle(attached: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.panel_use_screen)
    FilledIconToggleButton(
        checked = attached,
        onCheckedChange = { onClick() },
        modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.filledIconToggleButtonColors(containerColor = Color.Transparent),
    ) { Icon(AssistantIcons.Smartphone, contentDescription = label) }
}

/** What is going on, large enough to read at arm's length, and the one button that ends it. */
@Composable
private fun ActivityBar(state: PanelUiState, actions: PanelActions) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ActivityHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Text(
            voiceCaption(state),
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        FilledIconButton(
            onClick = { stopWhatever(state, actions) },
            modifier = Modifier.size(StopSize),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ),
        ) {
            Icon(AssistantIcons.Stop, contentDescription = stopLabel(state.voiceMode), modifier = Modifier.size(32.dp))
        }
    }
}

private fun stopWhatever(state: PanelUiState, actions: PanelActions) = when (state.voiceMode) {
    VoiceMode.SPEAKING -> actions.stopSpeaking()
    VoiceMode.WORKING -> if (state.generating) actions.stopGenerating() else actions.toggleListening()
    VoiceMode.LISTENING, VoiceMode.IDLE -> actions.toggleListening()
}

@Composable
internal fun voiceCaption(state: PanelUiState): String = when (state.voiceMode) {
    VoiceMode.SPEAKING -> stringResource(R.string.panel_speaking)
    VoiceMode.WORKING -> when {
        state.voice is VoiceState.Transcribing -> stringResource(R.string.panel_transcribing)
        state.toolActivity != null -> toolLabel(state.toolActivity)
        else -> stringResource(R.string.panel_thinking)
    }
    VoiceMode.LISTENING -> stringResource(
        if ((state.voice as? VoiceState.Listening)?.hearingSpeech == true) R.string.panel_hearing else R.string.panel_listening,
    )
    VoiceMode.IDLE -> stringResource(if (state.muted) R.string.live_muted else R.string.panel_tap_to_talk)
}

@Composable
private fun stopLabel(mode: VoiceMode): String = stringResource(
    when (mode) {
        VoiceMode.IDLE, VoiceMode.LISTENING -> R.string.panel_stop_listening
        VoiceMode.WORKING -> R.string.panel_stop
        VoiceMode.SPEAKING -> R.string.panel_interrupt
    },
)

/** Marks the moments that matter with a vibration, so they can be felt without looking. */
@Composable
private fun VoiceHaptics(mode: VoiceMode) {
    val haptics = LocalHapticFeedback.current
    val previous = remember { mutableStateOf(mode) }
    LaunchedEffect(mode) {
        val before = previous.value
        previous.value = mode
        when {
            mode == before -> Unit
            mode == VoiceMode.SPEAKING -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            mode == VoiceMode.LISTENING -> haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
            before == VoiceMode.LISTENING -> haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
        }
    }
}

// Sized for a glance and a thumb, above Material's 48 dp minimum.
private val ChipHeight = 48.dp
private val BarHeight = 64.dp
private val StopSize = 72.dp
private val ActivityHeight = 112.dp
private val SHEET_CREST = 260.dp

private val MAX_SHEET_WIDTH = 640.dp

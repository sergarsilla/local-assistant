package dev.localassistant.ui.panel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.localassistant.R
import dev.localassistant.llm.Role
import dev.localassistant.llm.UiMessage
import dev.localassistant.ui.components.VoiceGlow
import dev.localassistant.ui.components.VoiceMode
import dev.localassistant.ui.theme.AssistantIcons
import dev.localassistant.ui.theme.Spacing

/**
 * A spoken conversation, with the screen to itself: what was just said in type that reads from
 * a desk or a car mount, the light rising with whoever is talking, and four plain controls.
 * Tapping anywhere interrupts the reply.
 */
@Composable
internal fun LiveScreen(state: PanelUiState, actions: PanelActions, level: () -> Float, onType: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surface, contentColor = scheme.onSurface, modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    if (state.speaking) actions.stopSpeaking()
                },
            contentAlignment = Alignment.BottomCenter,
        ) {
            VoiceGlow(state.voiceMode, level, crest = LIVE_CREST, modifier = Modifier.matchParentSize())
            Column(
                Modifier
                    .widthIn(max = MAX_TEXT_WIDTH)
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = Spacing.xl)
                    .padding(bottom = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.l),
            ) {
                Row(Modifier.fillMaxWidth().padding(top = Spacing.s), horizontalArrangement = Arrangement.End) {
                    LanguageButton(state.language, actions::switchLanguage)
                }
                if (state.messages.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        Text(
                            stringResource(if (state.muted) R.string.live_muted else R.string.live_ready),
                            style = MaterialTheme.typography.displayMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                } else {
                    Transcript(state.messages, Modifier.weight(1f))
                }
                PanelNotices(state, actions)
                Status(state)
                LiveControls(state, actions, onType)
            }
        }
    }
}

/** The latest exchange large and at full strength; what came before stays above, quieter. */
@Composable
private fun Transcript(messages: List<UiMessage>, modifier: Modifier) {
    val list = rememberLazyListState()
    LaunchedEffect(messages.size, messages.last().text.length) { list.scrollToItem(messages.lastIndex, Int.MAX_VALUE) }
    val scheme = MaterialTheme.colorScheme
    val latest = messages.indexOfLast { it.role == Role.USER }
    LazyColumn(modifier.fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(Spacing.l, Alignment.Bottom)) {
        itemsIndexed(messages, key = { index, message -> "$index:${message.role}" }) { index, message ->
            if (message.text.isEmpty()) return@itemsIndexed
            val current = index >= latest
            when {
                message.role == Role.USER -> Text(
                    message.text,
                    style = MaterialTheme.typography.titleLarge,
                    color = if (current) scheme.primary else scheme.onSurfaceVariant,
                )
                else -> Text(
                    message.text.replace("**", ""),
                    style = if (current) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                    fontWeight = if (current) FontWeight.Medium else FontWeight.Normal,
                    color = if (current) scheme.onSurface else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Status(state: PanelUiState) {
    val text = when {
        state.voiceMode == VoiceMode.SPEAKING -> stringResource(R.string.live_interrupt)
        // The empty screen already says it, large.
        state.messages.isEmpty() && state.voiceMode in setOf(VoiceMode.LISTENING, VoiceMode.IDLE) -> ""
        else -> voiceCaption(state)
    }
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun LiveControls(state: PanelUiState, actions: PanelActions, onType: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        if (state.screenAvailable) {
            Control(
                AssistantIcons.Smartphone, stringResource(R.string.panel_use_screen), actions::toggleScreen,
                container = if (state.screenAttached) scheme.primary else scheme.surfaceContainerHighest,
                content = if (state.screenAttached) scheme.onPrimary else scheme.onSurface,
            )
        }
        Control(AssistantIcons.Keyboard, stringResource(R.string.live_type), onClick = {
            onType()
            actions.toggleConversationMode()
        })
        Control(
            if (state.muted) AssistantIcons.MicOff else AssistantIcons.Mic,
            stringResource(if (state.muted) R.string.live_unmute else R.string.live_mute),
            actions::toggleMute,
            container = if (state.muted) scheme.inverseSurface else scheme.surfaceContainerHighest,
            content = if (state.muted) scheme.inverseOnSurface else scheme.onSurface,
        )
        Control(
            Icons.Filled.Close, stringResource(R.string.live_end), actions::toggleConversationMode,
            container = scheme.error, content = scheme.onError,
        )
    }
}

/** A round button with its name under it: nobody should have to guess which one hangs up. */
@Composable
private fun Control(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    content: Color = MaterialTheme.colorScheme.onSurface,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(CONTROL),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = container, contentColor = content),
        ) { Icon(icon, contentDescription = label, modifier = Modifier.size(28.dp)) }
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clearAndSetSemantics {})
    }
}

private val CONTROL = 68.dp
private val LIVE_CREST = 460.dp
private val MAX_TEXT_WIDTH = 640.dp

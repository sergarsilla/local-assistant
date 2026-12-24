package dev.localassistant.ui.components

import android.graphics.RuntimeShader
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp

/** What the assistant is doing, in the terms its light can show. */
enum class VoiceMode { IDLE, LISTENING, WORKING, SPEAKING }

/**
 * The assistant's light: it rises from the bottom edge with whoever is talking, the user through
 * the microphone or the assistant through its voice, and drifts sideways while it thinks. It is
 * the state of the conversation, readable from the corner of the eye without any text.
 *
 * [level] is read once per frame, from 0 to about 0.15 as speech measures. [crest] is how high
 * the light reaches at its loudest. With animations turned off it stands still at a height that
 * still tells the states apart.
 */
@Composable
fun VoiceGlow(mode: VoiceMode, level: () -> Float, crest: Dp, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    // The wallpaper's own hue, turned towards warm when the assistant speaks and cool when it listens.
    val turn = when (mode) {
        VoiceMode.SPEAKING -> 48f
        VoiceMode.WORKING -> 24f
        else -> 0f
    }
    val near by animateColorAsState(scheme.primary.lit(turn), tween(COLOR_MS), label = "near")
    val middle by animateColorAsState(scheme.primary.lit(turn + 52f), tween(COLOR_MS), label = "middle")
    val far by animateColorAsState(scheme.primary.lit(turn - 36f), tween(COLOR_MS), label = "far")
    val rest by animateFloatAsState(
        when (mode) {
            VoiceMode.IDLE -> 0f
            VoiceMode.LISTENING -> 0.52f
            VoiceMode.WORKING -> 0.56f
            VoiceMode.SPEAKING -> 0.58f
        },
        tween(REST_MS),
        label = "rest",
    )
    val currentLevel by rememberUpdatedState(level)
    val currentMode by rememberUpdatedState(mode)
    var time by remember { mutableFloatStateOf(0f) }
    var loudness by remember { mutableFloatStateOf(0f) }
    val context = LocalContext.current
    val moves = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
    val visible = mode != VoiceMode.IDLE || rest > 0f

    LaunchedEffect(visible, moves) {
        if (!visible || !moves) return@LaunchedEffect
        var last = withInfiniteAnimationFrameNanos { it }
        while (true) {
            withInfiniteAnimationFrameNanos { now ->
                val seconds = (now - last) / 1e9f
                last = now
                time += seconds * if (currentMode == VoiceMode.WORKING) 2.2f else 1f
                val target = (currentLevel() * LEVEL_GAIN).coerceIn(0f, 1f)
                // Quick to rise with a word and slower to fall, the way a flame answers a breath.
                val pace = if (target > loudness) ATTACK else DECAY
                loudness += (target - loudness) * (1f - kotlin.math.exp(-pace * seconds))
            }
        }
    }

    val shader = remember { RuntimeShader(LIGHT) }
    val brush = remember(shader) { ShaderBrush(shader) }
    if (!visible) return
    Canvas(modifier) {
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("crest", crest.toPx())
        shader.setFloatUniform("time", time)
        shader.setFloatUniform("reach", (rest + 0.45f * loudness).coerceAtMost(1f))
        shader.setColorUniform("near", near.opaque())
        shader.setColorUniform("middle", middle.opaque())
        shader.setColorUniform("far", far.opaque())
        drawRect(brush, alpha = (rest * 3.2f).coerceIn(0f, 1f))
    }
}

/**
 * This colour as light rather than ink: theme colours are toned to carry text, and spread out
 * thin they look like dirt. A theme without a hue of its own gets [DEFAULT_HUE], or the light would be fog.
 */
private fun Color.lit(turn: Float): Color {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(toArgb(), it) }
    val hue = if (hsv[1] < GREY) DEFAULT_HUE else hsv[0]
    return Color.hsv((hue + turn + 360f) % 360f, 0.72f, 1f)
}

private fun Color.opaque() = copy(alpha = 1f).toArgb()

private const val GREY = 0.1f
private const val DEFAULT_HUE = 220f
private const val COLOR_MS = 600
private const val REST_MS = 450
private const val LEVEL_GAIN = 8f
private const val ATTACK = 18f
private const val DECAY = 5f

/** Three overlapping swells of light, each with its own pace, brightest along the bottom edge. */
private const val LIGHT = """
uniform float2 size;
uniform float crest;
uniform float time;
uniform float reach;
layout(color) uniform half4 near;
layout(color) uniform half4 middle;
layout(color) uniform half4 far;

float swell(float x, float shift, float width, float pace) {
    float slow = sin(x * width + time * pace + shift);
    float fast = sin(x * width * 1.9 - time * pace * 1.4 + shift * 2.3);
    return 0.66 + 0.24 * slow + 0.10 * fast;
}

float light(float up, float height) {
    float d = up / max(height, 1.0);
    return exp(-2.4 * d * d);
}

half4 main(float2 p) {
    float x = p.x / size.x;
    float up = size.y - p.y;
    float a = light(up, crest * reach * swell(x, 0.0, 3.1, 0.9) * 0.62);
    float b = light(up, crest * reach * swell(x, 2.1, 4.3, 0.7) * 0.80);
    float c = light(up, crest * reach * swell(x, 4.4, 2.6, 0.5));
    float side = 0.5 + 0.5 * sin(x * 3.6 + time * 0.6);
    float3 colour = mix(middle.rgb, near.rgb, side) * a + mix(near.rgb, middle.rgb, side) * b * 0.7 + far.rgb * c * 0.45;
    float weight = a + b * 0.7 + c * 0.45;
    float cover = 1.0 - (1.0 - 0.62 * a) * (1.0 - 0.36 * b) * (1.0 - 0.20 * c);
    // A trace of noise, or the long soft slopes band on the screen.
    float grain = (fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 128.0;
    cover = clamp(cover + grain * cover, 0.0, 1.0);
    return half4(half3(colour / max(weight, 0.001)) * half(cover), half(cover));
}
"""

package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.speech.AssistantVisualState
import com.example.ui.theme.SiaAmber
import com.example.ui.theme.SiaCyan
import com.example.ui.theme.SiaGreen
import com.example.ui.theme.SiaPink
import com.example.ui.theme.SiaRed
import com.example.ui.theme.SiaTextMuted
import com.example.ui.theme.SiaViolet
import kotlin.math.abs
import kotlin.math.sin

/**
 * Lightweight 7-bar reactive voice waveform rendered in a single Canvas pass.
 * Zero per-frame heap allocations; safe on low-end Android phones.
 */
@Composable
fun VoiceWaveformBar(
    state: AssistantVisualState,
    audioLevel: Float,
    modifier: Modifier = Modifier
) {
    val active = state == AssistantVisualState.LISTENING ||
        state == AssistantVisualState.SPEAKING ||
        state == AssistantVisualState.THINKING ||
        state == AssistantVisualState.EXECUTING

    val motion = rememberInfiniteTransition(label = "voice_wave")
    val phase by motion.animateFloat(
        initialValue = 0f,
        targetValue = 6.283185f,
        animationSpec = infiniteRepeatable(
            tween(if (state == AssistantVisualState.SPEAKING) 900 else 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase"
    )
    val shimmer by motion.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(780, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "wave_shimmer"
    )

    val barColor = when (state) {
        AssistantVisualState.LISTENING -> SiaCyan
        AssistantVisualState.SPEAKING -> SiaPink
        AssistantVisualState.THINKING -> SiaViolet
        AssistantVisualState.EXECUTING -> SiaAmber
        AssistantVisualState.PREPARING -> SiaAmber
        AssistantVisualState.ERROR -> SiaRed
        AssistantVisualState.PAUSED -> SiaTextMuted
        AssistantVisualState.IDLE -> SiaGreen.copy(alpha = 0.45f)
    }

    Canvas(
        modifier = modifier
            .width(96.dp)
            .height(26.dp)
    ) {
        val barCount = 7
        val barWidth = size.width / (barCount * 2f - 1f)
        val gap = barWidth
        val maxH = size.height
        val minH = maxH * 0.22f
        val level = audioLevel.coerceIn(0f, 1f)

        for (i in 0 until barCount) {
            val centerBias = 1f - abs(i - 3) * 0.22f
            val wave = ((sin(phase + i * 0.9f) + 1f) * 0.5f)
            val fraction = when (state) {
                AssistantVisualState.LISTENING -> (0.24f + level * 0.76f * (0.55f + wave * 0.45f)) * centerBias
                AssistantVisualState.SPEAKING -> (0.30f + wave * 0.68f * shimmer) * centerBias
                AssistantVisualState.THINKING, AssistantVisualState.EXECUTING -> (0.22f + wave * 0.46f) * centerBias
                else -> 0.16f * centerBias
            }
            val barH = (minH + (maxH - minH) * fraction).coerceIn(minH, maxH)
            val x = i * (barWidth + gap)
            val y = (maxH - barH) * 0.5f
            val color = if (active) barColor else Color(0xFF3E4C63)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidth, barH),
                cornerRadius = CornerRadius(barWidth * 0.5f, barWidth * 0.5f)
            )
        }
    }
}

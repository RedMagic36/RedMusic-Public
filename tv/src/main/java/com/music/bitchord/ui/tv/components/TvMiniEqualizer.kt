package com.music.bitchord.ui.tv.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Animated mini 3-bar equalizer indicator that displays next to the active playing song title,
 * 1:1 matching Apple Music TV / BitChord player styling.
 *
 * The animation is composed only while [isPlaying], so a paused row asks for no
 * frames, and the heights are read inside the draw block: a frame redraws three
 * bars and never recomposes or re-lays out the row they sit in.
 */
@Composable
fun TvMiniEqualizer(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = Color.White,
    maxHeight: Dp = 10.dp,
    barWidth: Dp = 2.dp,
    barSpacing: Dp = 2.dp,
) {
    val canvasModifier = modifier.size(width = barWidth * 3 + barSpacing * 2, height = maxHeight)
    if (!isPlaying) {
        Canvas(canvasModifier) { drawBars(barColor, barWidth, barSpacing, 0.40f, 0.70f, 0.40f) }
        return
    }
    val transition = rememberInfiniteTransition(label = "miniEqTransition")
    val bar1 = transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 420, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bar1",
    )
    val bar2 = transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 350, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bar2",
    )
    val bar3 = transition.animateFloat(
        initialValue = 0.40f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bar3",
    )
    Canvas(canvasModifier) { drawBars(barColor, barWidth, barSpacing, bar1.value, bar2.value, bar3.value) }
}

/** Three bars standing on the bottom edge, each [fractions] of the full height. */
private fun DrawScope.drawBars(color: Color, barWidth: Dp, barSpacing: Dp, vararg fractions: Float) {
    val width = barWidth.toPx()
    val step = width + barSpacing.toPx()
    val corner = CornerRadius(minOf(1.5.dp.toPx(), width / 2f))
    fractions.forEachIndexed { index, fraction ->
        val height = size.height * fraction
        drawRoundRect(
            color = color,
            topLeft = Offset(index * step, size.height - height),
            size = Size(width, height),
            cornerRadius = corner,
        )
    }
}

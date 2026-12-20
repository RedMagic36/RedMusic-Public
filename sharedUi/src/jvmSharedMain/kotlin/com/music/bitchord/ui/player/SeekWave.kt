package com.music.bitchord.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

/*
 * The waveform seek bar: rounded crests rising off the played part of the bar
 * while the music plays, in four layers drifting rightwards at slightly
 * different speeds. Adapted from LastWave
 * (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 *
 * LastWave draws the waves in four colours from the artwork. Here they are the
 * bar's own ink at four strengths, the main layer exactly the fill's, so the
 * played bar reads as one shape whose top edge moves. The waves are made up:
 * they move while the music plays, not with what it sounds like.
 */

/**
 * The waves' state between frames: where the shared clock is, and how far up
 * they are. Both are read only in the bar's draw, so a frame of waves costs a
 * redraw of the bar and nothing else.
 */
@Stable
internal class SeekWave {
    /** The shared clock, 0 until 2π over [WAVE_PERIOD_NANOS]. */
    var phase by mutableFloatStateOf(0f)

    /** 0 flat, 1 fully up. */
    internal val height = Animatable(0f)

    /**
     * One path per layer, built again each frame without allocating. Made on
     * the first frame with waves in it: most sliders never draw any.
     */
    internal val paths by lazy { Array(WaveLayers.size) { Path() } }
}

/**
 * Runs the waves' clock and their rise and fall. [rising] is whether they
 * should be up now; when it goes false they settle over [WAVE_SETTLE_MS],
 * still moving, and the clock stops once they are flat.
 */
@Composable
internal fun rememberSeekWave(rising: Boolean): SeekWave {
    val wave = remember { SeekWave() }
    LaunchedEffect(wave, rising) {
        val target = if (rising) 1f else 0f
        // A bar that never has waves never animates anything.
        if (wave.height.value != target) {
            launch {
                wave.height.animateTo(
                    targetValue = target,
                    animationSpec = tween(durationMillis = WAVE_SETTLE_MS, easing = LinearEasing),
                )
            }
        }
        // Picked up where the last run left it, so a pause or a scrub never
        // jumps the crests. Every layer turns a whole number of times per
        // period, so wrapping the clock is seamless too.
        val from = wave.phase
        var start = -1L
        while (rising || wave.height.value > 0f) {
            withFrameNanos { now ->
                if (start < 0L) start = now
                val elapsed = (now - start) % WAVE_PERIOD_NANOS
                wave.phase = (from + elapsed / WAVE_PERIOD_NANOS.toFloat() * WAVE_TWO_PI) % WAVE_TWO_PI
            }
            // About 30 frames a second, as LastWave paces it: the crests move
            // slowly enough not to need more, and the bar sits over a player
            // that otherwise has nothing to redraw while a song plays.
            delay(WAVE_FRAME_MS)
        }
    }
    return wave
}

/**
 * Draws [wave] standing on the top edge of the bar this scope draws, over the
 * played part, which ends at [end]. Draw it before the fill: each layer's foot
 * runs a pixel into the bar, under the fill, so no seam shows where the two
 * meet.
 */
internal fun DrawScope.drawSeekWave(wave: SeekWave, end: Float, color: Color) {
    val rise = wave.height.value
    if (rise <= 0f) return
    val width = size.width
    if (width <= 0f) return
    // A short flat stretch at the start of the bar, and the waves set down a
    // bar's height before the fill's rounded end.
    val startX = width * WAVE_LEAD_IN
    val endX = end - size.height
    val span = endX - startX
    if (span <= 2f) return
    val amplitude = WAVE_MAX_HEIGHT.toPx() * rise * waveProgressGain(span, width, size.height)
    if (amplitude <= 0.1f) return
    val leftTaper = minOf(width * 0.16f, span * 0.48f)
    val rightTaper = minOf(width * 0.18f, span * 0.50f)
    val step = WAVE_SAMPLE_STEP.toPx().coerceAtLeast(1f)
    val baseline = WAVE_FOOT_PX
    WaveLayers.forEachIndexed { index, layer ->
        val path = wave.paths[index]
        buildFluidWave(
            path = path,
            width = width,
            startX = startX,
            endX = endX,
            baseline = baseline,
            amplitude = amplitude * layer.height,
            leftTaper = leftTaper,
            rightTaper = rightTaper,
            step = step,
            phase = wave.phase,
            layer = layer,
        )
        drawPath(path, color.copy(alpha = color.alpha * layer.alpha))
    }
}

/** One layer: its height and strength against the main one, and its motion. */
internal class WaveLayer(
    val height: Float,
    val alpha: Float,
    /** Crest to crest, as a share of the bar's width. */
    val wavelength: Float,
    /** Whole wavelengths travelled per [WAVE_PERIOD_NANOS]. */
    val speed: Int,
    val offset: Float,
    /** Whole breaths, a tenth of the height each, per [WAVE_PERIOD_NANOS]. */
    val breathing: Int,
)

/**
 * Back to front, as LastWave stacks them: a broad layer behind, the main one
 * in the fill's own strength, then a smaller accent and highlight, which show
 * only where they run past the main crests.
 */
internal val WaveLayers = listOf(
    WaveLayer(height = 0.78f, alpha = 0.38f, wavelength = 0.31f, speed = 23, offset = 1.8f, breathing = 5),
    WaveLayer(height = 1f, alpha = 1f, wavelength = 0.35f, speed = 25, offset = 0.1f, breathing = 7),
    WaveLayer(height = 0.70f, alpha = 0.55f, wavelength = 0.28f, speed = 27, offset = 3.1f, breathing = 8),
    WaveLayer(height = 0.68f, alpha = 0.30f, wavelength = 0.25f, speed = 26, offset = 4.7f, breathing = 9),
)

/**
 * How much of their height the waves get over [span] pixels of played bar,
 * 0..1: nothing until the span is half a bar's [thickness] long, rising
 * smoothly to all of it over [WAVE_RAMP] of the bar's [width]. Early in a song
 * the waves are low and grow with it, rather than a full-height crest crammed
 * into a sliver.
 */
internal fun waveProgressGain(span: Float, width: Float, thickness: Float): Float {
    if (width <= 0f) return 0f
    return smoothWaveEdge((span - thickness * 0.5f) / (width * WAVE_RAMP))
}

/**
 * How high [layer]'s crest stands over [x] at [phase], in pixels: a train of
 * raised-cosine bumps, faded to nothing at both ends of [startX]..[endX]
 * across [leftTaper] and [rightTaper]. The bumps never quite reach zero in the
 * middle, so the layer never pinches off into separate islands.
 */
internal fun waveHeightAt(
    x: Float,
    width: Float,
    startX: Float,
    endX: Float,
    amplitude: Float,
    leftTaper: Float,
    rightTaper: Float,
    phase: Float,
    layer: WaveLayer,
): Float {
    if (x <= startX || x >= endX || width <= 0f) return 0f
    val waveNumber = WAVE_TWO_PI / (width * layer.wavelength)
    val travel = phase * layer.speed + layer.offset
    val gain = amplitude * breath(phase, layer)
    val left = smoothWaveEdge((x - startX) / leftTaper)
    val right = smoothWaveEdge((endX - x) / rightTaper)
    val bump = 0.5f + 0.5f * cos(waveNumber * x - travel)
    return gain * (0.02f + 0.98f * bump) * left * right
}

private fun breath(phase: Float, layer: WaveLayer): Float =
    0.90f + 0.10f * sin(phase * layer.breathing + layer.offset)

/**
 * [path] as [layer]'s crests over the bar: from [startX] to [endX] on
 * [baseline], up to [amplitude] above it. Built from cubic segments whose
 * tangents come from the contour's own derivative, so the joins are smooth and
 * both ends leave the baseline flat.
 */
private fun buildFluidWave(
    path: Path,
    width: Float,
    startX: Float,
    endX: Float,
    baseline: Float,
    amplitude: Float,
    leftTaper: Float,
    rightTaper: Float,
    step: Float,
    phase: Float,
    layer: WaveLayer,
) {
    path.reset()
    if (width <= 0f || endX <= startX || leftTaper <= 0f || rightTaper <= 0f) return
    path.moveTo(startX, baseline)

    val wavelength = width * layer.wavelength
    val waveNumber = WAVE_TWO_PI / wavelength
    val travel = phase * layer.speed + layer.offset
    val gain = amplitude * breath(phase, layer)

    fun heightAt(x: Float): Float =
        waveHeightAt(x, width, startX, endX, amplitude, leftTaper, rightTaper, phase, layer)

    // The same contour's slope, in screen y (down is positive).
    fun slopeAt(x: Float): Float {
        if (x <= startX || x >= endX) return 0f
        val u = (x - startX) / leftTaper
        val v = (endX - x) / rightTaper
        val left = smoothWaveEdge(u)
        val right = smoothWaveEdge(v)
        val leftSlope = smoothWaveEdgeDerivative(u) / leftTaper
        val rightSlope = -smoothWaveEdgeDerivative(v) / rightTaper
        val angle = waveNumber * x - travel
        val bump = 0.02f + 0.98f * (0.5f + 0.5f * cos(angle))
        val bumpSlope = -0.49f * waveNumber * sin(angle)
        return -gain * (bumpSlope * left * right + bump * (leftSlope * right + left * rightSlope))
    }

    // Denser where the tapers turn, never finer than a pixel.
    val sampleStep = minOf(step, leftTaper / 8f, rightTaper / 8f, wavelength / 32f).coerceAtLeast(1f)
    var x = startX
    var y = baseline
    var slope = 0f
    while (x < endX) {
        val nextX = minOf(x + sampleStep, endX)
        if (nextX <= x) break
        val nextY = if (nextX == endX) baseline else baseline - heightAt(nextX)
        val nextSlope = slopeAt(nextX)
        val dx = (nextX - x) / 3f
        path.cubicTo(
            x + dx, y + slope * dx,
            nextX - dx, nextY - nextSlope * dx,
            nextX, nextY,
        )
        x = nextX
        y = nextY
        slope = nextSlope
    }
    path.lineTo(endX, baseline)
    path.close()
}

/** Quintic smootherstep: flat in slope and curvature at both ends. */
internal fun smoothWaveEdge(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * t * (t * (t * 6f - 15f) + 10f)
}

private fun smoothWaveEdgeDerivative(value: Float): Float {
    if (value <= 0f || value >= 1f) return 0f
    val rest = 1f - value
    return 30f * value * value * rest * rest
}

private const val WAVE_TWO_PI = 6.2831855f

/** The shared clock's period. Every layer's speed and breath divides it whole. */
private const val WAVE_PERIOD_NANOS = 30_000_000_000L

private const val WAVE_FRAME_MS = 33L

/** How long the waves take to rise, and to settle when the music stops. */
private const val WAVE_SETTLE_MS = 350

/** The flat stretch at the start of the bar, as a share of its width. */
private const val WAVE_LEAD_IN = 0.04f

/** The share of the bar's width over which the waves grow to full height. */
private const val WAVE_RAMP = 0.28f

/**
 * The tallest crest. The bar's touch target leaves 14dp over the idle bar, so
 * the waves stay inside the slider's own box and never reach the title above.
 */
private val WAVE_MAX_HEIGHT = 12.dp

private val WAVE_SAMPLE_STEP = 1.5.dp

/** How far each layer's foot runs into the bar, under the fill. */
private const val WAVE_FOOT_PX = 1f

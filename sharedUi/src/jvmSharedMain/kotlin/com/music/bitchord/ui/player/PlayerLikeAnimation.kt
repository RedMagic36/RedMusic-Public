package com.music.bitchord.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.icons.OpalineIcons
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/*
 * The like button's two animations. A like sends a heart from the button to the
 * middle of the artwork, where it bursts in rings and rays, and back. An unlike
 * lifts the heart out of the button, cracks it down the middle, and lets the
 * halves fall towards the transport controls, crumbling into dust on the way.
 *
 * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native,
 * GNU GPL v3). LastWave draws both in its pink-red, with Android's own canvas
 * and regions, and leans the falling halves with the phone's tilt sensor. Here
 * the heart is the like button's own, in its red ([LikedHeartRed]), everything
 * is drawn with Compose alone so the desktop player shares it, and the halves
 * fall straight down.
 */

/** A tap on the like button, as the animations hear it. */
internal enum class LikeTap { LIKE, UNLIKE }

/**
 * Where the pieces the animations fly between are on screen, and the taps that
 * start them. The places are kept as the layouts that report them and read only
 * when a tap arrives, so nothing recomposes or redraws as they move; a layout
 * that has since left the screen is ignored.
 */
@Stable
internal class PlayerLikeMotion {
    internal var button: LayoutCoordinates? = null
    internal var artwork: LayoutCoordinates? = null
    internal var controls: LayoutCoordinates? = null
    internal val taps = MutableSharedFlow<LikeTap>(extraBufferCapacity = 4)

    /** The like button was tapped on a song that was [liked] before the tap. */
    fun tapped(liked: Boolean) {
        taps.tryEmit(if (liked) LikeTap.UNLIKE else LikeTap.LIKE)
    }
}

/** The player's [PlayerLikeMotion], for the button, the artwork and the controls to report to. */
internal val LocalPlayerLikeMotion = staticCompositionLocalOf<PlayerLikeMotion?> { null }

/** Marks the like button, where a heart starts. */
internal fun Modifier.likeButtonAnchor(motion: PlayerLikeMotion?): Modifier =
    if (motion == null) this else onGloballyPositioned { motion.button = it }

/** Marks the artwork, where a liked heart flies to. */
internal fun Modifier.likeArtworkAnchor(motion: PlayerLikeMotion?): Modifier =
    if (motion == null) this else onGloballyPositioned { motion.artwork = it }

/** Marks the transport controls, where a broken heart's halves fall to. */
internal fun Modifier.likeControlsAnchor(motion: PlayerLikeMotion?): Modifier =
    if (motion == null) this else onGloballyPositioned { motion.controls = it }

private fun LayoutCoordinates.centreInRoot(): Offset =
    positionInRoot() + Offset(size.width / 2f, size.height / 2f)

/**
 * The player's like button: a bare heart ([TitleGlyph]), filled red once the
 * song is liked, which also tells the like animations where it is and when it
 * is tapped.
 */
@Composable
internal fun LikeGlyph(liked: Boolean, onToggleLike: () -> Unit) {
    val motion = LocalPlayerLikeMotion.current
    TitleGlyph(
        icon = if (liked) OpalineIcons.FavoritesFill else OpalineIcons.Favorites,
        contentDescription = stringResource(
            if (liked) Res.string.remove_from_liked else Res.string.like,
        ),
        onClick = {
            motion?.tapped(liked)
            onToggleLike()
        },
        tint = if (liked) LikedHeartRed else LocalPlayerInk.current,
        haptic = if (liked) Haptic.ToggleOff else Haptic.ToggleOn,
        modifier = Modifier.likeButtonAnchor(motion),
    )
}

/** Holds the overlay's own layout, read when a tap arrives. */
private class OverlayFrame {
    var coordinates: LayoutCoordinates? = null
}

/**
 * Draws the like animations over the whole player. Lay it over everything the
 * player draws, the size of the player; it takes no touches.
 *
 * Plays nothing with the like animation switched off or under "Reduce
 * animation", and a tap made then is simply not animated.
 */
@Composable
internal fun PlayerLikeOverlay(motion: PlayerLikeMotion, modifier: Modifier = Modifier) {
    val enabled by PlayerSettings.likeAnimation.collectAsStateWithLifecycle()
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val running = enabled && !reduceAnimation
    val density = LocalDensity.current
    val frame = remember { OverlayFrame() }
    val outline = remember { heartOutlineOf(OpalineIcons.FavoritesFill) }
    val flightSize = with(density) { FLIGHT_HEART_SIZE.toPx() }
    val flightPath = remember(outline, flightSize) { outline?.toPath(flightSize) }
    var flight by remember { mutableStateOf<HeartFlight?>(null) }
    var heartbreak by remember { mutableStateOf<Heartbreak?>(null) }

    LaunchedEffect(motion, running, outline) {
        if (!running || outline == null) {
            flight = null
            heartbreak = null
            return@LaunchedEffect
        }
        var flightJob: Job? = null
        var breakJob: Job? = null
        motion.taps.collect { tap ->
            val host = frame.coordinates?.takeIf { it.isAttached } ?: return@collect
            val origin = host.positionInRoot()
            val button = motion.button?.takeIf { it.isAttached }
            val buttonCentre = button?.centreInRoot()?.minus(origin)
            val glyphPx = (button?.size?.width?.toFloat() ?: 0f) * GLYPH_SHARE
            when (tap) {
                LikeTap.LIKE -> {
                    heartbreak?.requestCancel()
                    flightJob?.cancel()
                    val target = motion.artwork?.takeIf { it.isAttached }?.centreInRoot()?.minus(origin)
                        ?: buttonCentre
                        ?: return@collect
                    val next = HeartFlight(
                        from = buttonCentre ?: target,
                        to = target,
                        fromScale = (glyphPx / flightSize).coerceIn(0.2f, 1f),
                    )
                    flight = next
                    flightJob = launch {
                        try {
                            next.run()
                        } finally {
                            if (flight === next) flight = null
                        }
                    }
                }
                LikeTap.UNLIKE -> {
                    flightJob?.cancel()
                    breakJob?.cancel()
                    val centre = buttonCentre ?: return@collect
                    val dpPx = density.density
                    val iconPx = glyphPx.takeIf { it > 0f } ?: (GLYPH_SIZE_DP * dpPx)
                    val rng = Random(System.nanoTime())
                    val halves = HeartHalves.split(outline, iconPx, rng)
                    val controlsY = motion.controls?.takeIf { it.isAttached }?.centreInRoot()?.y?.minus(origin.y)
                    val next = Heartbreak(
                        sim = createHeartbreakSimulation(
                            buttonLocal = centre,
                            controlsYLocal = controlsY,
                            overlayW = host.size.width.toFloat(),
                            overlayH = host.size.height.toFloat(),
                            buttonWidth = button?.size?.width?.toFloat() ?: (GLYPH_TOUCH_DP * dpPx),
                            iconSizePx = iconPx,
                            dpPx = dpPx,
                            halves = halves,
                            rng = rng,
                        ),
                        heart = outline.toPath(iconPx),
                        left = halves.leftPath(),
                        right = halves.rightPath(),
                        crack = halves.crackPath(),
                    )
                    heartbreak = next
                    breakJob = launch {
                        try {
                            next.sim.run()
                        } finally {
                            if (heartbreak === next) heartbreak = null
                        }
                    }
                }
            }
        }
    }

    val layerPaint = remember { Paint() }
    // Always laid out, so where it sits is known before the first tap.
    Box(modifier.onGloballyPositioned { frame.coordinates = it }) {
        val currentFlight = flight
        val currentBreak = heartbreak
        if (currentFlight != null || currentBreak != null) {
            // In the like button's red: the heart that flies out, and the one that
            // breaks, is the one the button showed.
            val heartColor = LikedHeartRed
            val crackColor = if (heartColor.luminance() > 0.5f) Color.Black else Color.White
            Canvas(Modifier.fillMaxSize()) {
                currentBreak?.let { drawHeartbreak(it, heartColor, crackColor, layerPaint) }
                if (currentFlight != null && flightPath != null) {
                    drawHeartFlight(currentFlight, flightPath, heartColor)
                }
            }
        }
    }
}

// ---- The like: a heart to the artwork and back ----

private class HeartFlight(val from: Offset, val to: Offset, val fromScale: Float) {
    val progress = Animatable(0f)
    val pop = Animatable(0.8f)

    suspend fun run() = coroutineScope {
        launch { pop.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) }
        progress.animateTo(1f, tween(durationMillis = FLIGHT_MS, easing = LinearEasing))
    }
}

private fun DrawScope.drawHeartFlight(flight: HeartFlight, heart: Path, ink: Color) {
    val p = flight.progress.value
    // Two rings and eight rays around the artwork's middle, once the heart is there.
    val burst = ((p - 0.22f) / 0.5f).coerceIn(0f, 1f)
    val visibility = ((p - 0.20f) / 0.10f).coerceIn(0f, 1f)
    val centre = flight.to
    val reach = BURST_RADIUS.toPx()
    if (visibility > 0f && burst < 1f) {
        repeat(2) { ring ->
            val travel = ((burst - ring * 0.12f) / (1f - ring * 0.12f)).coerceIn(0f, 1f)
            drawCircle(
                color = ink,
                center = centre,
                radius = reach * (0.36f + 0.6f * travel),
                alpha = (1f - travel) * 0.55f * visibility,
                style = Stroke(width = 2.dp.toPx()),
            )
        }
        repeat(8) { index ->
            val angle = index * PI / 4.0
            val direction = Offset(cos(angle).toFloat(), sin(angle).toFloat())
            val radius = reach * (0.44f + 0.5f * burst)
            drawLine(
                color = ink,
                start = centre + direction * radius,
                end = centre + direction * (radius + 10.dp.toPx() * (1f - burst)),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round,
                alpha = (1f - burst) * 0.8f * visibility,
            )
        }
    }
    // Out to the artwork over the first 30%, held there, and home over the last 40%.
    val travel = when {
        p < 0.30f -> FastOutSlowInEasing.transform(p / 0.30f)
        p < 0.60f -> 1f
        else -> 1f - FastOutSlowInEasing.transform((p - 0.60f) / 0.40f)
    }
    val arc = sin(PI.toFloat() * travel)
    val at = flight.from + (flight.to - flight.from) * travel + Offset(20.dp.toPx() * arc, 0f)
    val heartScale = (flight.fromScale + (1f - flight.fromScale) * travel) * flight.pop.value
    val alpha = ((1f - p) / 0.04f).coerceIn(0f, 1f)
    if (alpha <= 0f || heartScale <= 0f) return
    withTransform({
        translate(at.x, at.y)
        rotate(-12f * arc, Offset.Zero)
        scale(heartScale, heartScale, Offset.Zero)
    }) {
        drawPath(heart, color = ink, alpha = alpha)
    }
}

// ---- The unlike: a heart that breaks ----

private class Heartbreak(
    val sim: HeartbreakSimulation,
    val heart: Path,
    val left: Path,
    val right: Path,
    val crack: Path,
) {
    fun requestCancel() = sim.requestCancel()
}

private const val ANTICIPATION_SEC = 0.18f
private const val FRACTURE_OPEN_SEC = 0.055f
private const val MAX_PHYSICS_STEP_SEC = 0.025f
private const val MAX_LIFETIME_SEC = 1.65f
private const val TARGET_PARTICLES_PER_HALF = 84

internal class DustSpec(
    val localX: Float,
    val localY: Float,
    val triggerT: Float,
    val baseLifeSec: Float,
    val erodeRadius: Float,
    val biteJitterX: Float,
    val biteJitterY: Float,
    val radius: Float,
    val driftOutX: Float,
    val driftUpY: Float,
    val curlAmp: Float,
    val curlFreq: Float,
    val phase: Float,
    val shade: Float,
)

internal class ActiveParticle(
    var active: Boolean = false,
    var x: Float = 0f,
    var y: Float = 0f,
    var vx: Float = 0f,
    var vy: Float = 0f,
    var age: Float = 0f,
    var life: Float = 0.35f,
    var radius: Float = 2f,
    var curlAmp: Float = 0f,
    var curlFreq: Float = 5f,
    var phase: Float = 0f,
    var shade: Float = 0f,
)

internal class FragmentBody(
    val localBounds: Rect,
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    var rotationDeg: Float,
    var angularVel: Float,
    val gravity: Float,
    val damping: Float,
    var scale: Float,
    val endScale: Float,
    val specs: List<DustSpec>,
) {
    var dissolution: Float = 0f
    var nextSpecIndex: Int = 0
    val pool: Array<ActiveParticle> = Array(specs.size) { ActiveParticle() }
}

/**
 * The broken heart's physics, in the overlay's pixels: a short lift and swell
 * while the heart is still whole, then two halves flung apart and falling,
 * each eroding from its outer edge into specks of dust that drift and fade.
 * Nothing here draws; [drawHeartbreak] does, from what this leaves behind.
 */
internal class HeartbreakSimulation(
    val buttonCenter: Offset,
    val fractureCenter: Offset,
    val targetY: Float,
    val iconSizePx: Float,
    val dpPx: Float,
    val peakScale: Float,
    val intactMaxTiltDeg: Float,
    val safeLeft: Float,
    val safeRight: Float,
    val safeBottom: Float,
    val controlsLimitY: Float,
    val crackStrokePx: Float,
    val leftBody: FragmentBody,
    val rightBody: FragmentBody,
) {
    var elapsed: Float = 0f
    var fractured: Boolean = false
    var cancelRequested: Boolean = false
    var cancelFade: Float = 1f

    /** Moved on every frame, so the overlay's draw, and only its draw, follows the simulation. */
    var frameTick by mutableLongStateOf(0L)

    /** A like arrived mid-fall: everything fades out quickly. */
    fun requestCancel() {
        cancelRequested = true
    }

    fun step(dt: Float) {
        if (dt <= 0f) return
        elapsed += dt
        if (cancelRequested) {
            cancelFade = (cancelFade - dt / 0.11f).coerceAtLeast(0f)
        }

        if (elapsed < ANTICIPATION_SEC) {
            val u = (elapsed / ANTICIPATION_SEC).coerceIn(0f, 1f)
            val ease = 1f - (1f - u).pow(3f)
            val cx = buttonCenter.x + (fractureCenter.x - buttonCenter.x) * ease
            val cy = buttonCenter.y + (fractureCenter.y - buttonCenter.y) * ease
            val sc = 1f + (peakScale - 1f) * ease
            val rot = intactMaxTiltDeg * sin(PI.toFloat() * 0.5f * u)
            syncBodyToIntact(leftBody, cx, cy, sc, rot)
            syncBodyToIntact(rightBody, cx, cy, sc, rot)
            return
        }

        if (!fractured) {
            // Handed over at the peak, so position, scale and tilt run on unbroken.
            fractured = true
            syncBodyToIntact(leftBody, fractureCenter.x, fractureCenter.y, peakScale, intactMaxTiltDeg)
            syncBodyToIntact(rightBody, fractureCenter.x, fractureCenter.y, peakScale, intactMaxTiltDeg)
        }

        val postCrack = elapsed - ANTICIPATION_SEC
        val gravityRamp = (postCrack / FRACTURE_OPEN_SEC).coerceIn(0.35f, 1f)
        stepFragment(leftBody, dt, gravityRamp)
        stepFragment(rightBody, dt, gravityRamp)

        // The halves never cross over each other.
        val minGap = dpPx * 4f
        if (leftBody.x + minGap > rightBody.x) {
            val midX = (leftBody.x + rightBody.x) * 0.5f
            leftBody.x = midX - minGap * 0.5f
            rightBody.x = midX + minGap * 0.5f
            if (leftBody.vx > rightBody.vx) {
                val avgVx = (leftBody.vx + rightBody.vx) * 0.5f
                leftBody.vx = avgVx - dpPx * 6f
                rightBody.vx = avgVx + dpPx * 6f
            }
        }
    }

    private fun syncBodyToIntact(body: FragmentBody, cx: Float, cy: Float, sc: Float, rot: Float) {
        body.x = cx
        body.y = cy
        body.scale = sc
        body.rotationDeg = rot
    }

    private fun stepFragment(body: FragmentBody, dt: Float, gravityRamp: Float) {
        if (body.dissolution < 1f) {
            body.vx *= exp(-body.damping * dt)
            body.vx = body.vx.coerceIn(-290f * dpPx, 290f * dpPx)

            val fallSpan = (targetY - fractureCenter.y).coerceAtLeast(1f)
            val maxVy = maxOf(460f * dpPx, fallSpan * 2.8f)
            body.vy += body.gravity * gravityRamp * dt
            body.vy = body.vy.coerceIn(-45f * dpPx, maxVy)

            body.x += body.vx * dt
            body.y += body.vy * dt
            body.rotationDeg += body.angularVel * dt
            body.angularVel *= exp(-0.45f * dt)

            val fallProgress = ((body.y - fractureCenter.y) / fallSpan).coerceIn(0f, 1f)
            body.scale = peakScale + (body.endScale - peakScale) * fallProgress

            // Crumbling as it falls, from 12% of the drop to 92% of it; sooner
            // near the overlay's edges; and all of it by the end of its time.
            val normalDiss = heartSmoothstep(((fallProgress - 0.12f) / 0.80f).coerceIn(0f, 1f))
            val edgeProximity = computeEdgeProximity(body)
            val timeDiss = ((elapsed - (MAX_LIFETIME_SEC - 0.35f)) / 0.25f).coerceIn(0f, 1f)

            val targetDiss = maxOf(normalDiss, edgeProximity, timeDiss)
            if (cancelRequested) {
                body.dissolution = (body.dissolution + dt * 4.5f).coerceAtMost(1f)
            } else {
                // Only ever onwards: what has crumbled never grows back.
                body.dissolution = maxOf(body.dissolution, targetDiss).coerceIn(0f, 1f)
            }

            emitReadyParticles(body, edgeProximity, fallProgress)
        }

        stepParticles(body, dt)
    }

    private fun computeEdgeProximity(body: FragmentBody): Float {
        val extents = rotatedBoundsExtents(body.localBounds, body.scale, body.rotationDeg)
        val visLeft = body.x + extents[0]
        val visRight = body.x + extents[1]
        val visTop = body.y + extents[2]
        val visBottom = body.y + extents[3]

        val margin = 46f * dpPx
        val distLeft = (visLeft - safeLeft).coerceAtLeast(0f)
        val distRight = (safeRight - visRight).coerceAtLeast(0f)
        val distBottom = (minOf(safeBottom, controlsLimitY + 14f * dpPx) - visBottom).coerceAtLeast(0f)
        val distTop = (visTop - 4f * dpPx).coerceAtLeast(0f)

        val lookaheadSec = 0.28f
        val timeLeft = if (body.vx < -4f) distLeft / -body.vx else Float.POSITIVE_INFINITY
        val timeRight = if (body.vx > 4f) distRight / body.vx else Float.POSITIVE_INFINITY

        val distFactor = maxOf(
            1f - distLeft / margin,
            1f - distRight / margin,
            1f - distBottom / margin,
            1f - distTop / (20f * dpPx),
        ).coerceIn(0f, 1f)
        val timeFactor = maxOf(
            1f - timeLeft / lookaheadSec,
            1f - timeRight / lookaheadSec,
        ).coerceIn(0f, 1f)

        return maxOf(distFactor, timeFactor * 0.94f).pow(1.15f)
    }

    private fun emitReadyParticles(body: FragmentBody, edgeProximity: Float, fallProgress: Float) {
        val rad = body.rotationDeg * (PI.toFloat() / 180f)
        val cosR = cos(rad)
        val sinR = sin(rad)
        val lifeFactor = (1f - 0.58f * edgeProximity) *
            (1f - 0.35f * ((fallProgress - 0.65f) / 0.35f).coerceIn(0f, 1f))
        val lifeScale = lifeFactor.coerceIn(0.32f, 1f)

        while (body.nextSpecIndex < body.specs.size) {
            val spec = body.specs[body.nextSpecIndex]
            if (body.dissolution < spec.triggerT) break

            val p = body.pool[body.nextSpecIndex]
            val sx = spec.localX * body.scale
            val sy = spec.localY * body.scale
            p.active = true
            p.x = body.x + sx * cosR - sy * sinR
            p.y = body.y + sx * sinR + sy * cosR
            p.vx = body.vx * 0.26f + spec.driftOutX
            p.vy = body.vy * 0.22f + spec.driftUpY
            p.age = 0f
            p.life = (spec.baseLifeSec * lifeScale).coerceAtLeast(0.14f)
            p.radius = spec.radius * (0.85f + 0.15f * (body.scale / peakScale))
            p.curlAmp = spec.curlAmp
            p.curlFreq = spec.curlFreq
            p.phase = spec.phase
            p.shade = spec.shade
            body.nextSpecIndex++
        }
    }

    private fun stepParticles(body: FragmentBody, dt: Float) {
        val airDrag = exp(-3.4f * dt)
        val upwardBuoyancy = -52f * dpPx
        val edgeLimitY = minOf(safeBottom, controlsLimitY + 14f * dpPx)

        for (i in 0 until body.nextSpecIndex) {
            val p = body.pool[i]
            if (!p.active) continue

            p.vx *= airDrag
            p.vy = p.vy * airDrag + upwardBuoyancy * dt
            val curlVx = cos(p.age * p.curlFreq + p.phase) * p.curlAmp
            p.x += (p.vx + curlVx) * dt
            p.y += p.vy * dt

            // Specks age faster as they near the overlay's edges or the controls.
            val distToEdge = minOf(
                p.x - p.radius - safeLeft,
                safeRight - (p.x + p.radius),
                edgeLimitY - (p.y + p.radius),
            )
            val edgeBoost = if (distToEdge < 18f * dpPx) {
                val u = 1f - (distToEdge / (18f * dpPx)).coerceIn(0f, 1f)
                1f + 3.2f * u
            } else {
                1f
            }
            p.age += dt * edgeBoost * (if (cancelRequested) 3.5f else 1f)
            if (p.age >= p.life || distToEdge <= 0f) {
                p.active = false
            }
        }
    }

    fun isFinished(): Boolean {
        if (elapsed >= MAX_LIFETIME_SEC) return true
        if (cancelRequested && cancelFade <= 0f) return true
        if (elapsed < ANTICIPATION_SEC) return false
        if (leftBody.dissolution < 1f || rightBody.dissolution < 1f) return false
        for (i in 0 until leftBody.nextSpecIndex) if (leftBody.pool[i].active) return false
        for (i in 0 until rightBody.nextSpecIndex) if (rightBody.pool[i].active) return false
        return true
    }

    /** Steps on the frame clock until everything has crumbled away, or the time is up. */
    suspend fun run() {
        var last = -1L
        while (true) {
            var finished = false
            withFrameNanos { now ->
                if (last < 0L) {
                    last = now
                    frameTick = now
                    return@withFrameNanos
                }
                val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.08f)
                last = now
                // Long frames in two steps, so a stall can't fling the halves.
                val subSteps = if (dt > MAX_PHYSICS_STEP_SEC) 2 else 1
                repeat(subSteps) { step(dt / subSteps) }
                frameTick = now
                finished = isFinished()
            }
            if (finished) break
        }
    }
}

/**
 * Sets the broken heart's course: where it lifts to before it cracks, how hard
 * the halves are thrown, and where they fall to — the transport controls'
 * middle line at [controlsYLocal], or well below the button when they aren't
 * on screen. Everything is in the overlay's pixels.
 */
internal fun createHeartbreakSimulation(
    buttonLocal: Offset,
    controlsYLocal: Float?,
    overlayW: Float,
    overlayH: Float,
    buttonWidth: Float,
    iconSizePx: Float,
    dpPx: Float,
    halves: HeartHalves,
    rng: Random,
): HeartbreakSimulation {
    val peakScale = 1.68f + rng.nextFloat() * 0.14f
    val safePad = 6f * dpPx
    val liftPx = 38f * dpPx + rng.nextFloat() * 6f * dpPx
    val maxTopSafeY = iconSizePx * peakScale * 0.65f + safePad
    val safeLeft = safePad
    val safeRight = (overlayW - safePad).coerceAtLeast(safeLeft + iconSizePx)
    val safeBottom = (overlayH - safePad).coerceAtLeast(maxTopSafeY + iconSizePx)

    val fractureCenter = Offset(
        x = buttonLocal.x.coerceIn(safeLeft + iconSizePx * 0.6f, safeRight - iconSizePx * 0.6f),
        y = (buttonLocal.y - liftPx).coerceAtLeast(maxTopSafeY),
    )

    val fallbackControlsY = buttonLocal.y + maxOf(buttonWidth * 3.1f, 145f * dpPx)
    val targetY = ((controlsYLocal ?: fallbackControlsY) - buttonWidth * 0.12f)
        .coerceIn(fractureCenter.y + maxOf(buttonWidth * 1.4f, 68f * dpPx), safeBottom - iconSizePx * 0.45f)

    // Gravity worked out from the drop on this screen, so the fall takes the
    // same time on any device.
    val fallDistance = (targetY - fractureCenter.y).coerceAtLeast(60f * dpPx)
    val nominalFallSec = 0.72f
    val baseGravity = (2f * fallDistance) / (nominalFallSec * nominalFallSec)

    val leftSpecs = sampleDustSpecs(halves, isRight = false, iconSizePx = iconSizePx, dpPx = dpPx, rng = rng)
    val rightSpecs = sampleDustSpecs(halves, isRight = true, iconSizePx = iconSizePx, dpPx = dpPx, rng = rng)

    val sharedDamping = 1.55f + rng.nextFloat() * 0.35f
    val leftBody = FragmentBody(
        localBounds = halves.leftBounds,
        x = buttonLocal.x,
        y = buttonLocal.y,
        vx = -(62f + rng.nextFloat() * 34f) * dpPx,
        vy = -(12f + rng.nextFloat() * 20f) * dpPx,
        rotationDeg = 0f,
        angularVel = -(36f + rng.nextFloat() * 28f),
        gravity = baseGravity * (0.93f + rng.nextFloat() * 0.14f),
        damping = sharedDamping + (rng.nextFloat() - 0.5f) * 0.15f,
        scale = 1f,
        endScale = peakScale * (0.86f + rng.nextFloat() * 0.08f),
        specs = leftSpecs,
    )
    val rightBody = FragmentBody(
        localBounds = halves.rightBounds,
        x = buttonLocal.x,
        y = buttonLocal.y,
        vx = (60f + rng.nextFloat() * 34f) * dpPx,
        vy = -(10f + rng.nextFloat() * 22f) * dpPx,
        rotationDeg = 0f,
        angularVel = 36f + rng.nextFloat() * 28f,
        gravity = baseGravity * (0.93f + rng.nextFloat() * 0.14f),
        damping = sharedDamping + (rng.nextFloat() - 0.5f) * 0.15f,
        scale = 1f,
        endScale = peakScale * (0.86f + rng.nextFloat() * 0.08f),
        specs = rightSpecs,
    )

    return HeartbreakSimulation(
        buttonCenter = buttonLocal,
        fractureCenter = fractureCenter,
        targetY = targetY,
        iconSizePx = iconSizePx,
        dpPx = dpPx,
        peakScale = peakScale,
        intactMaxTiltDeg = (rng.nextFloat() - 0.5f) * 5f,
        safeLeft = safeLeft,
        safeRight = safeRight,
        safeBottom = safeBottom,
        controlsLimitY = targetY + buttonWidth * 0.45f,
        crackStrokePx = 1.4f * dpPx,
        leftBody = leftBody,
        rightBody = rightBody,
    )
}

private fun rotatedBoundsExtents(bounds: Rect, scale: Float, rotDeg: Float): FloatArray {
    val rad = rotDeg * (PI.toFloat() / 180f)
    val c = cos(rad)
    val s = sin(rad)
    val lx0 = bounds.left * scale
    val lx1 = bounds.right * scale
    val ly0 = bounds.top * scale
    val ly1 = bounds.bottom * scale

    val x0 = lx0 * c - ly0 * s
    val y0 = lx0 * s + ly0 * c
    val x1 = lx1 * c - ly0 * s
    val y1 = lx1 * s + ly0 * c
    val x2 = lx0 * c - ly1 * s
    val y2 = lx0 * s + ly1 * c
    val x3 = lx1 * c - ly1 * s
    val y3 = lx1 * s + ly1 * c

    return floatArrayOf(
        minOf(x0, x1, x2, x3),
        maxOf(x0, x1, x2, x3),
        minOf(y0, y1, y2, y3),
        maxOf(y0, y1, y2, y3),
    )
}

private fun heartSmoothstep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/**
 * The specks one half turns into, picked off a jittered grid over the half,
 * outer and upper edges first, so it crumbles from the outside in.
 */
private fun sampleDustSpecs(
    halves: HeartHalves,
    isRight: Boolean,
    iconSizePx: Float,
    dpPx: Float,
    rng: Random,
): List<DustSpec> {
    val b = if (isRight) halves.rightBounds else halves.leftBounds
    if (b.width <= 1f || b.height <= 1f) return emptyList()

    val side = if (isRight) 1f else -1f
    val halfSpan = (iconSizePx * 0.5f).coerceAtLeast(1f)
    val cols = 10
    val rows = 13
    val stepX = b.width / cols
    val stepY = b.height / rows
    val cellSize = maxOf(stepX, stepY, dpPx * 1.5f)
    val list = ArrayList<DustSpec>(cols * rows)

    for (r in 0 until rows) {
        for (c in 0 until cols) {
            val lx = b.left + (c + 0.2f + rng.nextFloat() * 0.6f) * stepX
            val ly = b.top + (r + 0.2f + rng.nextFloat() * 0.6f) * stepY
            if (!halves.contains(lx, ly, isRight)) continue

            val outerBias = (side * lx / halfSpan).coerceIn(0f, 1f)
            val topBias = ((halfSpan - ly) / (2f * halfSpan)).coerceIn(0f, 1f)
            val rawScore = (1f - (0.56f * outerBias + 0.44f * topBias)) * 0.64f + rng.nextFloat() * 0.36f
            val triggerT = rawScore.coerceIn(0.02f, 0.80f)

            list += DustSpec(
                localX = lx,
                localY = ly,
                triggerT = triggerT,
                baseLifeSec = 0.28f + rng.nextFloat() * 0.20f,
                erodeRadius = cellSize * (1.05f + rng.nextFloat() * 0.45f),
                biteJitterX = (rng.nextFloat() - 0.5f) * cellSize * 0.48f,
                biteJitterY = (rng.nextFloat() - 0.5f) * cellSize * 0.48f,
                radius = dpPx * (1.15f + rng.nextFloat() * 1.35f),
                driftOutX = side * dpPx * (12f + rng.nextFloat() * 34f),
                driftUpY = -dpPx * (8f + rng.nextFloat() * 28f),
                curlAmp = dpPx * (5f + rng.nextFloat() * 12f),
                curlFreq = 5f + rng.nextFloat() * 6f,
                phase = rng.nextFloat() * (2f * PI.toFloat()),
                shade = (rng.nextFloat() - 0.35f) * 0.30f,
            )
        }
    }

    if (list.size > TARGET_PARTICLES_PER_HALF) {
        list.shuffle(rng)
        return list.subList(0, TARGET_PARTICLES_PER_HALF).sortedBy { it.triggerT }
    }
    list.sortBy { it.triggerT }
    return list
}

private fun DrawScope.drawHeartbreak(
    heartbreak: Heartbreak,
    ink: Color,
    crackColor: Color,
    layerPaint: Paint,
) {
    val sim = heartbreak.sim
    // Read so the draw, and only the draw, follows every step.
    sim.frameTick
    val globalFade = sim.cancelFade.coerceIn(0f, 1f)
    if (globalFade <= 0f) return

    if (sim.elapsed < ANTICIPATION_SEC) {
        val body = sim.leftBody
        withTransform({
            translate(body.x, body.y)
            rotate(body.rotationDeg, Offset.Zero)
            scale(body.scale, body.scale, Offset.Zero)
        }) {
            drawPath(heartbreak.heart, color = ink, alpha = globalFade)
        }
        return
    }

    drawFragment(sim, sim.leftBody, heartbreak.left, ink, layerPaint, globalFade)
    drawFragment(sim, sim.rightBody, heartbreak.right, ink, layerPaint, globalFade)

    // The crack flashes down the middle as the halves part.
    val postCrack = sim.elapsed - ANTICIPATION_SEC
    if (postCrack in 0f..FRACTURE_OPEN_SEC * 1.25f) {
        val u = (postCrack / (FRACTURE_OPEN_SEC * 1.25f)).coerceIn(0f, 1f)
        val crackVis = sin(PI.toFloat() * u) * globalFade
        val midX = (sim.leftBody.x + sim.rightBody.x) * 0.5f
        val midY = (sim.leftBody.y + sim.rightBody.y) * 0.5f
        val sc = (sim.leftBody.scale + sim.rightBody.scale) * 0.5f
        val rot = (sim.leftBody.rotationDeg + sim.rightBody.rotationDeg) * 0.5f
        withTransform({
            translate(midX, midY)
            rotate(rot, Offset.Zero)
            scale(sc, sc, Offset.Zero)
        }) {
            drawPath(
                path = heartbreak.crack,
                color = crackColor,
                alpha = 0.6f * crackVis,
                style = Stroke(width = sim.crackStrokePx / sc, cap = StrokeCap.Round),
            )
        }
    }

    drawParticles(sim, sim.leftBody, ink, globalFade)
    drawParticles(sim, sim.rightBody, ink, globalFade)
}

private fun DrawScope.drawFragment(
    sim: HeartbreakSimulation,
    body: FragmentBody,
    half: Path,
    ink: Color,
    layerPaint: Paint,
    globalFade: Float,
) {
    val d = body.dissolution
    if (d >= 1f) return

    val tailFade = (1f - ((d - 0.88f) / 0.12f).coerceIn(0f, 1f)) * globalFade
    if (tailFade <= 0f) return

    withTransform({
        translate(body.x, body.y)
        rotate(body.rotationDeg, Offset.Zero)
        scale(body.scale, body.scale, Offset.Zero)
    }) {
        if (d <= 0.005f) {
            drawPath(half, color = ink, alpha = globalFade)
        } else {
            // Bitten away where it has crumbled: the half and its bites in a
            // layer of their own, so the bites take out only the half.
            val pad = sim.iconSizePx * 0.8f
            val canvas = drawContext.canvas
            canvas.saveLayer(Rect(-pad, -pad, pad, pad), layerPaint)
            drawPath(half, color = ink, alpha = tailFade)
            for (i in 0 until body.nextSpecIndex) {
                val s = body.specs[i]
                val localU = ((d - s.triggerT) / 0.18f).coerceIn(0f, 1f)
                val erode = s.erodeRadius * (0.45f + 1.25f * (1f - (1f - localU) * (1f - localU)))
                drawCircle(
                    color = Color.Black,
                    radius = erode,
                    center = Offset(s.localX, s.localY),
                    blendMode = BlendMode.DstOut,
                )
                drawCircle(
                    color = Color.Black,
                    radius = erode * 0.68f,
                    center = Offset(s.localX + s.biteJitterX, s.localY + s.biteJitterY),
                    blendMode = BlendMode.DstOut,
                )
            }
            canvas.restore()
        }
    }
}

private fun DrawScope.drawParticles(
    sim: HeartbreakSimulation,
    body: FragmentBody,
    ink: Color,
    globalFade: Float,
) {
    val edgeLimitY = minOf(sim.safeBottom, sim.controlsLimitY + 14f * sim.dpPx)
    val fadeBand = 16f * sim.dpPx

    for (i in 0 until body.nextSpecIndex) {
        val p = body.pool[i]
        if (!p.active) continue

        val tau = (p.age / p.life).coerceIn(0f, 1f)
        val distEdge = minOf(
            p.x - p.radius - sim.safeLeft,
            sim.safeRight - (p.x + p.radius),
            edgeLimitY - (p.y + p.radius),
        )
        val edgeAlpha = (distEdge / fadeBand).coerceIn(0f, 1f)
        // Some specks a little brighter, some a little fainter, as LastWave
        // shades them lighter and darker.
        val alpha = (1f - tau).pow(1.3f) * (0.90f + p.shade) * edgeAlpha * globalFade
        if (alpha <= 0.01f) continue

        drawCircle(
            color = ink,
            radius = p.radius * (1f - 0.72f * tau),
            center = Offset(p.x, p.y),
            alpha = alpha.coerceAtMost(1f),
        )
    }
}

// ---- The heart's shape ----

/**
 * One drawing step of the heart's outline, in units of the glyph's box with
 * its middle at 0,0: the like button's heart spans about -0.42..0.42 across.
 */
internal sealed class HeartStep {
    class MoveTo(val x: Float, val y: Float) : HeartStep()
    class LineTo(val x: Float, val y: Float) : HeartStep()
    class QuadTo(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : HeartStep()
    class CubicTo(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val x3: Float,
        val y3: Float,
    ) : HeartStep()
    object Close : HeartStep()
}

/**
 * The like button's filled heart as plain geometry: the steps that draw it, and
 * the same outline flattened to polygons for telling inside from out.
 */
internal class HeartOutline(val steps: List<HeartStep>) {
    /** Each closed run of the outline, as points. */
    val rings: List<List<Offset>> = flattenHeart(steps)

    val bounds: Rect = run {
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        rings.forEach { ring ->
            ring.forEach { p ->
                left = minOf(left, p.x)
                right = maxOf(right, p.x)
                top = minOf(top, p.y)
                bottom = maxOf(bottom, p.y)
            }
        }
        if (left > right) Rect.Zero else Rect(left, top, right, bottom)
    }

    /** Whether [x], [y], in the outline's units, is inside the heart (even-odd). */
    fun contains(x: Float, y: Float): Boolean {
        var inside = false
        rings.forEach { ring ->
            var j = ring.size - 1
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[j]
                if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) {
                    inside = !inside
                }
                j = i
            }
        }
        return inside
    }

    /** The heart as a path [size] pixels across its box, its middle at 0,0. */
    fun toPath(size: Float): Path = Path().apply {
        steps.forEach { step ->
            when (step) {
                is HeartStep.MoveTo -> moveTo(step.x * size, step.y * size)
                is HeartStep.LineTo -> lineTo(step.x * size, step.y * size)
                is HeartStep.QuadTo -> quadraticTo(step.x1 * size, step.y1 * size, step.x2 * size, step.y2 * size)
                is HeartStep.CubicTo -> cubicTo(
                    step.x1 * size, step.y1 * size,
                    step.x2 * size, step.y2 * size,
                    step.x3 * size, step.y3 * size,
                )
                HeartStep.Close -> close()
            }
        }
    }
}

private fun flattenHeart(steps: List<HeartStep>): List<List<Offset>> {
    val rings = ArrayList<List<Offset>>()
    var ring = ArrayList<Offset>()
    var current = Offset.Zero
    fun finish() {
        if (ring.size >= 3) rings += ring
        ring = ArrayList()
    }
    steps.forEach { step ->
        when (step) {
            is HeartStep.MoveTo -> {
                finish()
                current = Offset(step.x, step.y)
                ring += current
            }
            is HeartStep.LineTo -> {
                current = Offset(step.x, step.y)
                ring += current
            }
            is HeartStep.QuadTo -> {
                val from = current
                for (k in 1..CURVE_STEPS) {
                    val t = k / CURVE_STEPS.toFloat()
                    val u = 1f - t
                    ring += Offset(
                        u * u * from.x + 2f * u * t * step.x1 + t * t * step.x2,
                        u * u * from.y + 2f * u * t * step.y1 + t * t * step.y2,
                    )
                }
                current = Offset(step.x2, step.y2)
            }
            is HeartStep.CubicTo -> {
                val from = current
                for (k in 1..CURVE_STEPS) {
                    val t = k / CURVE_STEPS.toFloat()
                    val u = 1f - t
                    ring += Offset(
                        u * u * u * from.x + 3f * u * u * t * step.x1 + 3f * u * t * t * step.x2 + t * t * t * step.x3,
                        u * u * u * from.y + 3f * u * u * t * step.y1 + 3f * u * t * t * step.y2 + t * t * t * step.y3,
                    )
                }
                current = Offset(step.x3, step.y3)
            }
            HeartStep.Close -> {
                finish()
                ring.firstOrNull()?.let { current = it }
            }
        }
    }
    finish()
    return rings
}

/** Points per curve when the outline is flattened. */
private const val CURVE_STEPS = 8

/**
 * [icon]'s outline as [HeartStep]s, its groups' moves, turns and scales applied
 * and its viewport mapped onto a unit box centred on 0,0 — the same place on
 * the box an [androidx.compose.material3.Icon] draws it. Null if the icon uses
 * a step this doesn't follow (arcs, reflected curves) or draws nothing.
 */
internal fun heartOutlineOf(icon: ImageVector): HeartOutline? {
    val steps = ArrayList<HeartStep>()
    val toUnit = Affine.translate(-0.5f, -0.5f)
        .then(Affine.scale(1f / icon.viewportWidth, 1f / icon.viewportHeight))
    if (!collectSteps(icon.root, toUnit, steps) || steps.isEmpty()) return null
    return HeartOutline(steps)
}

private fun collectSteps(group: VectorGroup, parent: Affine, out: MutableList<HeartStep>): Boolean {
    // A group's own transform, as Compose applies it: about its pivot, scaled,
    // then turned, then moved.
    val own = Affine.translate(group.translationX + group.pivotX, group.translationY + group.pivotY)
        .then(Affine.rotate(group.rotation))
        .then(Affine.scale(group.scaleX, group.scaleY))
        .then(Affine.translate(-group.pivotX, -group.pivotY))
    val world = parent.then(own)
    for (index in 0 until group.size) {
        val node = group[index]
        val ok = if (node is VectorGroup) {
            collectSteps(node, world, out)
        } else if (node is VectorPath) {
            collectPath(node.pathData, world, out)
        } else {
            true
        }
        if (!ok) return false
    }
    return true
}

private fun collectPath(nodes: List<PathNode>, world: Affine, out: MutableList<HeartStep>): Boolean {
    var x = 0f
    var y = 0f
    var startX = 0f
    var startY = 0f
    fun moveTo(nx: Float, ny: Float) {
        x = nx
        y = ny
        startX = nx
        startY = ny
        val p = world.map(nx, ny)
        out += HeartStep.MoveTo(p.x, p.y)
    }
    fun lineTo(nx: Float, ny: Float) {
        x = nx
        y = ny
        val p = world.map(nx, ny)
        out += HeartStep.LineTo(p.x, p.y)
    }
    fun quadTo(x1: Float, y1: Float, x2: Float, y2: Float) {
        val c = world.map(x1, y1)
        val e = world.map(x2, y2)
        out += HeartStep.QuadTo(c.x, c.y, e.x, e.y)
        x = x2
        y = y2
    }
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        val c1 = world.map(x1, y1)
        val c2 = world.map(x2, y2)
        val e = world.map(x3, y3)
        out += HeartStep.CubicTo(c1.x, c1.y, c2.x, c2.y, e.x, e.y)
        x = x3
        y = y3
    }
    for (node in nodes) {
        when (node) {
            is PathNode.MoveTo -> moveTo(node.x, node.y)
            is PathNode.RelativeMoveTo -> moveTo(x + node.dx, y + node.dy)
            is PathNode.LineTo -> lineTo(node.x, node.y)
            is PathNode.RelativeLineTo -> lineTo(x + node.dx, y + node.dy)
            is PathNode.HorizontalTo -> lineTo(node.x, y)
            is PathNode.RelativeHorizontalTo -> lineTo(x + node.dx, y)
            is PathNode.VerticalTo -> lineTo(x, node.y)
            is PathNode.RelativeVerticalTo -> lineTo(x, y + node.dy)
            is PathNode.QuadTo -> quadTo(node.x1, node.y1, node.x2, node.y2)
            is PathNode.RelativeQuadTo -> quadTo(x + node.dx1, y + node.dy1, x + node.dx2, y + node.dy2)
            is PathNode.CurveTo -> cubicTo(node.x1, node.y1, node.x2, node.y2, node.x3, node.y3)
            is PathNode.RelativeCurveTo ->
                cubicTo(x + node.dx1, y + node.dy1, x + node.dx2, y + node.dy2, x + node.dx3, y + node.dy3)
            PathNode.Close -> {
                out += HeartStep.Close
                x = startX
                y = startY
            }
            else -> return false
        }
    }
    return true
}

/** A 2D affine map: x' = a·x + c·y + e, y' = b·x + d·y + f. */
private class Affine(
    val a: Float,
    val b: Float,
    val c: Float,
    val d: Float,
    val e: Float,
    val f: Float,
) {
    fun map(x: Float, y: Float): Offset = Offset(a * x + c * y + e, b * x + d * y + f)

    /** This after [inner]: [inner] applies first. */
    fun then(inner: Affine): Affine = Affine(
        a = a * inner.a + c * inner.b,
        b = b * inner.a + d * inner.b,
        c = a * inner.c + c * inner.d,
        d = b * inner.c + d * inner.d,
        e = a * inner.e + c * inner.f + e,
        f = b * inner.e + d * inner.f + f,
    )

    companion object {
        fun translate(x: Float, y: Float) = Affine(1f, 0f, 0f, 1f, x, y)
        fun scale(x: Float, y: Float) = Affine(x, 0f, 0f, y, 0f, 0f)
        fun rotate(degrees: Float): Affine {
            val rad = degrees * (PI.toFloat() / 180f)
            val cosR = cos(rad)
            val sinR = sin(rad)
            return Affine(cosR, sinR, -sinR, cosR, 0f, 0f)
        }
    }
}

/**
 * Where a heart [iconSizePx] across breaks in two: a zigzag crack from just
 * above the cleft to just below the point, jittered a little each time. The
 * halves are told apart by which side of the crack a point falls, so nothing
 * here needs a path; [leftPath] and [rightPath] cut the drawn halves.
 */
internal class HeartHalves private constructor(
    private val outline: HeartOutline,
    private val iconSizePx: Float,
    /** The crack from top to bottom, run on vertically past both ends of the heart. */
    private val seam: List<Offset>,
) {
    val leftBounds: Rect
    val rightBounds: Rect

    init {
        val heart = Rect(
            outline.bounds.left * iconSizePx,
            outline.bounds.top * iconSizePx,
            outline.bounds.right * iconSizePx,
            outline.bounds.bottom * iconSizePx,
        )
        val inner = seam.filter { it.y in heart.top..heart.bottom }
        val seamMin = inner.minOfOrNull { it.x } ?: 0f
        val seamMax = inner.maxOfOrNull { it.x } ?: 0f
        leftBounds = Rect(heart.left, heart.top, seamMax.coerceAtLeast(heart.left), heart.bottom)
        rightBounds = Rect(seamMin.coerceAtMost(heart.right), heart.top, heart.right, heart.bottom)
    }

    /** The crack's x at height [y]. */
    fun seamXAt(y: Float): Float {
        if (y <= seam.first().y) return seam.first().x
        for (i in 1 until seam.size) {
            val a = seam[i - 1]
            val b = seam[i]
            if (y <= b.y) {
                val t = if (b.y == a.y) 0f else (y - a.y) / (b.y - a.y)
                return a.x + (b.x - a.x) * t
            }
        }
        return seam.last().x
    }

    /** Whether [x], [y], in pixels from the heart's middle, is in the right half, or the left. */
    fun contains(x: Float, y: Float, right: Boolean): Boolean {
        if (!outline.contains(x / iconSizePx, y / iconSizePx)) return false
        return (x >= seamXAt(y)) == right
    }

    /** The left half as drawn: the heart, cut along the crack. */
    fun leftPath(): Path = cut(side = -1f)

    /** The right half as drawn. */
    fun rightPath(): Path = cut(side = 1f)

    private fun cut(side: Float): Path {
        val far = iconSizePx * 1.15f * side
        val clip = Path().apply {
            moveTo(seam.first().x, seam.first().y)
            for (i in 1 until seam.size) lineTo(seam[i].x, seam[i].y)
            lineTo(far, seam.last().y)
            lineTo(far, seam.first().y)
            close()
        }
        return Path().apply { op(outline.toPath(iconSizePx), clip, PathOperation.Intersect) }
    }

    /** The crack itself, only between the heart's top and bottom. */
    fun crackPath(): Path = Path().apply {
        val inner = seam.subList(1, seam.size - 1)
        inner.forEachIndexed { index, p -> if (index == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
    }

    companion object {
        private val ZIGZAG_Y = floatArrayOf(-0.68f, -0.34f, -0.05f, 0.24f, 0.52f, 0.80f)
        private val ZIGZAG_X = floatArrayOf(0f, 0.12f, -0.13f, 0.15f, -0.11f, 0.06f)

        fun split(outline: HeartOutline, iconSizePx: Float, rng: Random): HeartHalves {
            val half = iconSizePx * 0.56f
            val points = ArrayList<Offset>(ZIGZAG_Y.size + 2)
            points += Offset(0f, -half * 1.15f)
            for (i in ZIGZAG_Y.indices) {
                val jitter = if (i == 0) 0f else (rng.nextFloat() - 0.5f) * 0.07f
                points += Offset((ZIGZAG_X[i] + jitter) * half, ZIGZAG_Y[i] * half)
            }
            points += Offset(0f, half * 1.15f)
            return HeartHalves(outline, iconSizePx, points)
        }
    }
}

/** How long the liked heart's trip to the artwork and back takes. */
private const val FLIGHT_MS = 1300

/** The flying heart's box at the artwork, as LastWave sizes its heart icon. */
private val FLIGHT_HEART_SIZE = 88.dp

/** How far out the burst's rings and rays reach from the artwork's middle. */
private val BURST_RADIUS = 90.dp

/** The like glyph's heart against its touch box: 24dp in 40dp, see [TitleGlyph]. */
private const val GLYPH_SHARE = 24f / 40f

/** The heart's size, for a button that hasn't reported its own yet: [TITLE_GLYPH_SIZE]. */
private const val GLYPH_SIZE_DP = 24f

/** The button's width, likewise: [TITLE_GLYPH_TOUCH]. */
private const val GLYPH_TOUCH_DP = 40f

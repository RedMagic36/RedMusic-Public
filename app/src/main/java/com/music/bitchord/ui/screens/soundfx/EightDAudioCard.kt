package com.music.bitchord.ui.screens.soundfx

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.IosSlider
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.screens.settings.SettingsGroup
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun EightDAudioCard(
    modifier: Modifier = Modifier,
) {
    val enabled by AppSettings.eightDEnabled.collectAsStateWithLifecycle()
    val speed by AppSettings.eightDRotationSpeed.collectAsStateWithLifecycle()
    val depth by AppSettings.eightDDepth.collectAsStateWithLifecycle()
    val reverbLevel by AppSettings.eightDReverbLevel.collectAsStateWithLifecycle()

    val haptics = rememberHaptics()

    val roomDesc = when {
        reverbLevel < 0.35f -> stringResource(R.string.eight_d_room_small)
        reverbLevel < 0.70f -> stringResource(R.string.eight_d_room_medium)
        else -> stringResource(R.string.eight_d_room_large)
    }

    val contentAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.40f,
        animationSpec = tween(220),
        label = "eightDAlpha",
    )

    SettingsGroup(
        topSpacing = 8.dp,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header Row: Title, Reset Button, Toggle Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.eight_d_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.eight_d_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                IconButton(
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.resetEightD()
                    },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = SfIcons.Cached,
                        contentDescription = stringResource(R.string.eight_d_reset),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Spacer(Modifier.width(8.dp))

                IosSwitch(
                    checked = enabled,
                    onCheckedChange = {
                        haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                        AppSettings.setEightDEnabled(it)
                    },
                )
            }

            Spacer(Modifier.height(14.dp))

            // Radar Orbit Visualizer
            EightDOrbitVisualizer(
                enabled = enabled,
                speedHz = speed,
                depth = depth,
            )

            Spacer(Modifier.height(14.dp))

            // Controls Column
            Column(modifier = Modifier.graphicsLayer { alpha = contentAlpha }) {
                // Preset Chips Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val isChill = (speed - 0.08f).let { it > -0.02f && it < 0.02f } &&
                        (depth - 0.45f).let { it > -0.05f && it < 0.05f }
                    val isBalanced = (speed - 0.15f).let { it > -0.02f && it < 0.02f } &&
                        (depth - 0.85f).let { it > -0.05f && it < 0.05f }
                    val isExtreme = (speed - 0.50f).let { it > -0.03f && it < 0.03f } &&
                        (depth - 1.0f).let { it > -0.05f && it < 0.05f }

                    FilterChip(
                        selected = isChill,
                        onClick = {
                            if (enabled) {
                                haptics.play(Haptic.Select)
                                AppSettings.setEightDRotationSpeed(0.08f)
                                AppSettings.setEightDDepth(0.45f)
                                AppSettings.setEightDReverbLevel(0.20f)
                            }
                        },
                        label = { Text(stringResource(R.string.eight_d_preset_chill), fontSize = 13.sp) },
                        enabled = enabled,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )

                    FilterChip(
                        selected = isBalanced,
                        onClick = {
                            if (enabled) {
                                haptics.play(Haptic.Select)
                                AppSettings.setEightDRotationSpeed(0.15f)
                                AppSettings.setEightDDepth(0.85f)
                                AppSettings.setEightDReverbLevel(0.40f)
                            }
                        },
                        label = { Text(stringResource(R.string.eight_d_preset_balanced), fontSize = 13.sp) },
                        enabled = enabled,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )

                    FilterChip(
                        selected = isExtreme,
                        onClick = {
                            if (enabled) {
                                haptics.play(Haptic.Select)
                                AppSettings.setEightDRotationSpeed(0.50f)
                                AppSettings.setEightDDepth(1.0f)
                                AppSettings.setEightDReverbLevel(0.85f)
                            }
                        },
                        label = { Text(stringResource(R.string.eight_d_preset_extreme), fontSize = 13.sp) },
                        enabled = enabled,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }

                Spacer(Modifier.height(16.dp))

                // Slider 1: Rotation Speed
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.eight_d_rotation_speed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = String.format("%.2f Hz", speed),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                IosSlider(
                    value = speed,
                    onValueChange = { AppSettings.setEightDRotationSpeed(it) },
                    valueRange = 0.05f..0.50f,
                    enabled = enabled,
                )

                Spacer(Modifier.height(14.dp))

                // Slider 2: Spatial Depth
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.eight_d_depth),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${(depth * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                IosSlider(
                    value = depth,
                    onValueChange = { AppSettings.setEightDDepth(it) },
                    valueRange = 0f..1f,
                    enabled = enabled,
                )

                Spacer(Modifier.height(14.dp))

                // Slider 3: Room Reverb
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.eight_d_room_reverb),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${(reverbLevel * 100).roundToInt()}% · $roomDesc",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                IosSlider(
                    value = reverbLevel,
                    onValueChange = { AppSettings.setEightDReverbLevel(it) },
                    valueRange = 0f..1f,
                    enabled = enabled,
                )
            }
        }
    }
}

@Composable
private fun EightDOrbitVisualizer(
    enabled: Boolean,
    speedHz: Float,
    depth: Float,
    modifier: Modifier = Modifier,
) {
    val angle = remember { mutableFloatStateOf(0f) }
    // A frame-by-frame orbit is exactly what Reduce animation is for: the orb
    // holds still where the sound starts instead.
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()

    LaunchedEffect(enabled, speedHz, reduceAnimation) {
        if (!enabled || reduceAnimation) {
            angle.floatValue = 0f
            return@LaunchedEffect
        }
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val delta = (now - last) / 1e9f
                    angle.floatValue = (angle.floatValue + delta * 360f * speedHz) % 360f
                }
                last = now
            }
        }
    }

    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val crosshairColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val beamColor = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 0.35f else 0.12f)
    val orbColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    val headColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.85f else 0.45f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(150.dp),
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = minOf(size.width * 0.36f, size.height * 0.44f)

        // 3 concentric radar rings
        repeat(3) { index ->
            drawCircle(
                color = gridColor,
                radius = maxRadius * (index + 1) / 3f,
                center = center,
                style = Stroke(1.dp.toPx()),
            )
        }

        // Crosshairs
        drawLine(
            color = crosshairColor,
            start = Offset(center.x - maxRadius, center.y),
            end = Offset(center.x + maxRadius, center.y),
            strokeWidth = 1.dp.toPx(),
        )
        drawLine(
            color = crosshairColor,
            start = Offset(center.x, center.y - maxRadius),
            end = Offset(center.x, center.y + maxRadius),
            strokeWidth = 1.dp.toPx(),
        )

        // Orbiting Sound Orb
        val radians = (angle.floatValue - 90f) * (PI.toFloat() / 180f)
        val orbitRadius = maxRadius * (0.28f + depth.coerceIn(0f, 1f) * 0.72f)
        val source = Offset(
            x = center.x + cos(radians) * orbitRadius,
            y = center.y + sin(radians) * orbitRadius,
        )

        // Connecting sound beam
        drawLine(
            color = beamColor,
            start = center,
            end = source,
            strokeWidth = 1.5.dp.toPx(),
        )

        // Glowing outer orb halo
        drawCircle(
            color = orbColor.copy(alpha = 0.25f),
            radius = 9.dp.toPx(),
            center = source,
        )
        // Core sound orb
        drawCircle(
            color = orbColor,
            radius = 5.dp.toPx(),
            center = source,
        )

        // Headphones glyph in center
        val headsetRadius = maxRadius * 0.22f
        drawArc(
            color = headColor,
            startAngle = 200f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(center.x - headsetRadius, center.y - headsetRadius),
            size = Size(headsetRadius * 2f, headsetRadius * 2f),
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
        )
        // Left earcup
        drawRoundRect(
            color = headColor,
            topLeft = Offset(center.x - headsetRadius - 2.dp.toPx(), center.y - 4.dp.toPx()),
            size = Size(4.dp.toPx(), 12.dp.toPx()),
        )
        // Right earcup
        drawRoundRect(
            color = headColor,
            topLeft = Offset(center.x + headsetRadius - 2.dp.toPx(), center.y - 4.dp.toPx()),
            size = Size(4.dp.toPx(), 12.dp.toPx()),
        )
    }
}

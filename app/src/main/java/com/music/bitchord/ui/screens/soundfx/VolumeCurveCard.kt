package com.music.bitchord.ui.screens.soundfx

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.IosSlider
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.screens.settings.SettingsGroup
import kotlin.math.roundToInt

/**
 * A ceiling on how loud the app plays, and nothing else: the sink scales the
 * player's own volume by it (see [AppSettings.volumeCeiling]), so a fade or a
 * crossfade keeps its shape and only ends lower. It used to bend the player's
 * volume along an exponent too, which did nothing at full volume and reshaped
 * every fade; the phone's volume steps never went through it at all.
 */
@Composable
fun VolumeCurveCard(
    modifier: Modifier = Modifier,
) {
    val enabled by AppSettings.volumeCurveEnabled.collectAsStateWithLifecycle()
    val limit by AppSettings.volumeCurveLimit.collectAsStateWithLifecycle()

    val haptics = rememberHaptics()

    val contentAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.40f,
        animationSpec = tween(220),
        label = "volumeCurveAlpha",
    )

    SettingsGroup(
        topSpacing = 8.dp,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.fx_volume_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.fx_volume_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                IconButton(
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.setVolumeCurveLimit(1.0f)
                    },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = SfIcons.Cached,
                        contentDescription = stringResource(R.string.fx_volume_reset),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Spacer(Modifier.width(8.dp))

                IosSwitch(
                    checked = enabled,
                    onCheckedChange = {
                        haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                        AppSettings.setVolumeCurveEnabled(it)
                    },
                )
            }

            Spacer(Modifier.height(14.dp))

            VolumeLimitVisualizer(
                enabled = enabled,
                limit = limit,
            )

            Spacer(Modifier.height(14.dp))

            Column(modifier = Modifier.graphicsLayer { alpha = contentAlpha }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.fx_volume_limit),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${(limit * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                IosSlider(
                    value = limit,
                    onValueChange = { AppSettings.setVolumeCurveLimit((it * 100).roundToInt() / 100f) },
                    valueRange = 0.20f..1.0f,
                    enabled = enabled,
                )
            }
        }
    }
}

/**
 * The player's volume in, the output's out: the dashed diagonal is no limit,
 * the solid line what the limit leaves of it.
 */
@Composable
private fun VolumeLimitVisualizer(
    enabled: Boolean,
    limit: Float,
    modifier: Modifier = Modifier,
) {
    val axisColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)
    val refColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f)
    val lineColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(110.dp),
    ) {
        val pad = 16.dp.toPx()
        val graphWidth = size.width - pad * 2
        val graphHeight = size.height - pad * 2

        // Axis box
        drawRect(
            color = axisColor,
            topLeft = Offset(pad, pad),
            size = androidx.compose.ui.geometry.Size(graphWidth, graphHeight),
            style = Stroke(1.dp.toPx()),
        )

        // No limit, for reference
        drawLine(
            color = refColor,
            start = Offset(pad, pad + graphHeight),
            end = Offset(pad + graphWidth, pad),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
        )

        val top = if (enabled) limit.coerceIn(0f, 1f) else 1f
        drawLine(
            color = lineColor,
            start = Offset(pad, pad + graphHeight),
            end = Offset(pad + graphWidth, pad + graphHeight - top * graphHeight),
            strokeWidth = 2.5.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

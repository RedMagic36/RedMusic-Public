package com.music.bitchord.ui.screens.soundfx

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

private data class ReverbPresetItem(
    val id: String,
    val nameRes: Int,
    val mix: Float,
    val roomSize: Float,
    val damping: Float,
    val wet: Float,
    val width: Float,
    val preDelayMs: Float,
    val lowCutHz: Float,
)

private val Presets = listOf(
    ReverbPresetItem("room", R.string.fx_reverb_room, 0.50f, 0.55f, 0.45f, 0.60f, 1.0f, 12f, 180f),
    ReverbPresetItem("studio", R.string.fx_reverb_studio, 0.40f, 0.30f, 0.65f, 0.45f, 0.8f, 5f, 250f),
    ReverbPresetItem("bathroom", R.string.fx_reverb_bathroom, 0.50f, 0.42f, 0.05f, 0.70f, 0.6f, 2f, 120f),
    ReverbPresetItem("plate", R.string.fx_reverb_plate, 0.45f, 0.65f, 0.10f, 0.55f, 1.0f, 0f, 300f),
    ReverbPresetItem("hall", R.string.fx_reverb_hall, 0.50f, 0.78f, 0.35f, 0.60f, 1.0f, 25f, 150f),
    ReverbPresetItem("cathedral", R.string.fx_reverb_cathedral, 0.55f, 0.95f, 0.20f, 0.70f, 1.0f, 40f, 120f),
    ReverbPresetItem("stadium", R.string.fx_reverb_stadium, 0.60f, 0.90f, 0.50f, 0.65f, 1.0f, 60f, 200f),
    ReverbPresetItem("dream", R.string.fx_reverb_dream, 0.70f, 0.93f, 0.60f, 0.85f, 1.0f, 30f, 300f),
)

@Composable
fun ReverbCard(
    modifier: Modifier = Modifier,
) {
    val enabled by AppSettings.reverbEnabled.collectAsStateWithLifecycle()
    val mix by AppSettings.reverbMix.collectAsStateWithLifecycle()
    val roomSize by AppSettings.reverbRoomSize.collectAsStateWithLifecycle()
    val damping by AppSettings.reverbDamping.collectAsStateWithLifecycle()
    val width by AppSettings.reverbWidth.collectAsStateWithLifecycle()
    val preDelayMs by AppSettings.reverbPreDelayMs.collectAsStateWithLifecycle()
    val lowCutHz by AppSettings.reverbLowCutHz.collectAsStateWithLifecycle()
    val presetId by AppSettings.reverbPresetId.collectAsStateWithLifecycle()

    var fineTuningOpen by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()

    val contentAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.40f,
        animationSpec = tween(220),
        label = "reverbAlpha",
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
                        text = stringResource(R.string.fx_reverb_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.fx_reverb_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                IconButton(
                    onClick = {
                        haptics.play(Haptic.Select)
                        val defaultP = Presets.first()
                        AppSettings.applyReverbPreset(
                            defaultP.id, defaultP.mix, defaultP.roomSize, defaultP.damping,
                            defaultP.wet, defaultP.width, defaultP.preDelayMs, defaultP.lowCutHz,
                        )
                    },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = SfIcons.Cached,
                        contentDescription = stringResource(R.string.fx_reverb_reset),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Spacer(Modifier.width(8.dp))

                IosSwitch(
                    checked = enabled,
                    onCheckedChange = {
                        haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                        AppSettings.setReverbEnabled(it)
                    },
                )
            }

            Spacer(Modifier.height(14.dp))

            // Presets Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Presets.forEach { p ->
                    FilterChip(
                        selected = presetId == p.id,
                        onClick = {
                            if (enabled) {
                                haptics.play(Haptic.Select)
                                AppSettings.applyReverbPreset(
                                    p.id, p.mix, p.roomSize, p.damping,
                                    p.wet, p.width, p.preDelayMs, p.lowCutHz,
                                )
                            }
                        },
                        label = { Text(stringResource(p.nameRes), fontSize = 13.sp) },
                        enabled = enabled,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }

                if (presetId == "custom") {
                    FilterChip(
                        selected = true,
                        onClick = {},
                        label = { Text(stringResource(R.string.fx_reverb_custom), fontSize = 13.sp) },
                        enabled = enabled,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Controls Column
            Column(modifier = Modifier.graphicsLayer { alpha = contentAlpha }) {
                // Slider 1: Mix
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.fx_mix),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${(mix * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                IosSlider(
                    value = mix,
                    onValueChange = { AppSettings.setReverbMix(it) },
                    valueRange = 0f..1f,
                    enabled = enabled,
                )

                Spacer(Modifier.height(14.dp))

                // Slider 2: Room Size
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.fx_room_size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${(roomSize * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                IosSlider(
                    value = roomSize,
                    onValueChange = { AppSettings.setReverbRoomSize(it) },
                    valueRange = 0f..1f,
                    enabled = enabled,
                )

                Spacer(Modifier.height(14.dp))

                // Slider 3: Damping
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.fx_damping),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${(damping * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                IosSlider(
                    value = damping,
                    onValueChange = { AppSettings.setReverbDamping(it) },
                    valueRange = 0f..1f,
                    enabled = enabled,
                )

                // Fine Tuning Toggle Button
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = {
                            haptics.play(Haptic.Select)
                            fineTuningOpen = !fineTuningOpen
                        },
                        enabled = enabled,
                    ) {
                        Text(
                            text = stringResource(if (fineTuningOpen) R.string.fx_fine_tune_hide else R.string.fx_fine_tune),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                // Fine Tuning Options (Expandable)
                AnimatedVisibility(visible = fineTuningOpen && enabled) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(8.dp))

                        // Width
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.fx_width),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${(width * 100).roundToInt()}%",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        IosSlider(
                            value = width,
                            onValueChange = { AppSettings.setReverbWidth(it) },
                            valueRange = 0f..1f,
                            enabled = enabled,
                        )

                        Spacer(Modifier.height(14.dp))

                        // Pre-delay
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.fx_pre_delay),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${preDelayMs.roundToInt()} ms",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        IosSlider(
                            value = preDelayMs,
                            onValueChange = { AppSettings.setReverbPreDelayMs(it) },
                            valueRange = 0f..120f,
                            enabled = enabled,
                        )

                        Spacer(Modifier.height(14.dp))

                        // Low Cut
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.fx_low_cut),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${lowCutHz.roundToInt()} Hz",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        val logLowCut = log10(lowCutHz.coerceIn(20f, 1000f))
                        IosSlider(
                            value = logLowCut,
                            onValueChange = { AppSettings.setReverbLowCutHz(10.0.pow(it.toDouble()).toFloat()) },
                            valueRange = log10(20f)..log10(1000f),
                            enabled = enabled,
                        )
                    }
                }
            }
        }
    }
}

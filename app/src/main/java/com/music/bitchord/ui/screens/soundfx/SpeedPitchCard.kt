package com.music.bitchord.ui.screens.soundfx

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SpeedPitchCard(
    modifier: Modifier = Modifier,
) {
    val speed by AppSettings.playbackSpeed.collectAsStateWithLifecycle()
    val preservePitch by AppSettings.playbackPreservePitch.collectAsStateWithLifecycle()
    val pitchSemitones by AppSettings.playbackPitchSemitones.collectAsStateWithLifecycle()
    // Collected, not read off the flow: the Reverb card switches it, and the
    // Slowed chips have to follow.
    val reverbOn by AppSettings.reverbEnabled.collectAsStateWithLifecycle()

    val haptics = rememberHaptics()
    val isNormal = speed == 1.0f && preservePitch && pitchSemitones == 0f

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
                        text = stringResource(R.string.fx_speed_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(
                            if (preservePitch) R.string.fx_pitch_stays else R.string.fx_pitch_follows,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Step Down Button [-]. A 32 dp circle in a 48 dp touch target,
                // whose margin is also the gap to its neighbours.
                val slowerLabel = stringResource(R.string.fx_speed_down)
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(role = Role.Button) {
                            haptics.play(Haptic.Select)
                            val newSpeed = ((speed - 0.05f) * 100).roundToInt() / 100f
                            AppSettings.setPlaybackSpeed(newSpeed.coerceIn(0.50f, 2.00f))
                        }
                        .semantics { contentDescription = slowerLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "−",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                }

                // Current Speed Readout
                Text(
                    text = String.format("%.2f×", speed),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )

                // Step Up Button [+]
                val fasterLabel = stringResource(R.string.fx_speed_up)
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(role = Role.Button) {
                            haptics.play(Haptic.Select)
                            val newSpeed = ((speed + 0.05f) * 100).roundToInt() / 100f
                            AppSettings.setPlaybackSpeed(newSpeed.coerceIn(0.50f, 2.00f))
                        }
                        .semantics { contentDescription = fasterLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "+",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                }

                // Reset Button
                IconButton(
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.resetPlaybackSpeedAndPitch()
                    },
                    enabled = !isNormal,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = SfIcons.Cached,
                        contentDescription = stringResource(R.string.fx_speed_reset),
                        tint = if (!isNormal) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp),
                    )
                }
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
                // Normal
                FilterChip(
                    selected = speed == 1.0f && preservePitch && pitchSemitones == 0f,
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.resetPlaybackSpeedAndPitch()
                    },
                    label = { Text(stringResource(R.string.fx_speed_normal), fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                )

                // Slowed, and Slowed + Reverb: one or the other, never both.
                // Slowed takes the reverb off, or after Slowed + Reverb it would
                // change nothing you could hear or see.
                val isSlowed = (speed - 0.85f).let { it > -0.02f && it < 0.02f } && !preservePitch
                FilterChip(
                    selected = isSlowed && !reverbOn,
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.setPlaybackSpeed(0.85f)
                        AppSettings.setPlaybackPreservePitch(false)
                        AppSettings.setPlaybackPitchSemitones(0f)
                        AppSettings.setReverbEnabled(false)
                    },
                    label = { Text(stringResource(R.string.fx_speed_slowed), fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                )

                // Slowed + Reverb
                FilterChip(
                    selected = isSlowed && reverbOn,
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.setPlaybackSpeed(0.85f)
                        AppSettings.setPlaybackPreservePitch(false)
                        AppSettings.setPlaybackPitchSemitones(0f)
                        AppSettings.setReverbEnabled(true)
                        AppSettings.setReverbMix(0.55f)
                        AppSettings.setReverbRoomSize(0.75f)
                    },
                    label = { Text(stringResource(R.string.fx_speed_slowed_reverb), fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                )

                // Nightcore
                val isNightcore = (speed - 1.25f).let { it > -0.02f && it < 0.02f } && !preservePitch
                FilterChip(
                    selected = isNightcore,
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.setPlaybackSpeed(1.25f)
                        AppSettings.setPlaybackPreservePitch(false)
                        AppSettings.setPlaybackPitchSemitones(0f)
                    },
                    label = { Text(stringResource(R.string.fx_speed_nightcore), fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                )

                // 0.75x
                FilterChip(
                    selected = (speed - 0.75f).let { it > -0.02f && it < 0.02f } && preservePitch,
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.setPlaybackSpeed(0.75f)
                        AppSettings.setPlaybackPreservePitch(true)
                    },
                    label = { Text("0.75×", fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                )

                // 1.50x
                FilterChip(
                    selected = (speed - 1.50f).let { it > -0.02f && it < 0.02f } && preservePitch,
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.setPlaybackSpeed(1.50f)
                        AppSettings.setPlaybackPreservePitch(true)
                    },
                    label = { Text("1.50×", fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                )

                // 2.00x
                FilterChip(
                    selected = (speed - 2.00f).let { it > -0.02f && it < 0.02f } && preservePitch,
                    onClick = {
                        haptics.play(Haptic.Select)
                        AppSettings.setPlaybackSpeed(2.00f)
                        AppSettings.setPlaybackPreservePitch(true)
                    },
                    label = { Text("2.00×", fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                )
            }

            Spacer(Modifier.height(16.dp))

            // Speed Slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.speed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = String.format("%.2f×", speed),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(6.dp))
            IosSlider(
                value = speed,
                onValueChange = { AppSettings.setPlaybackSpeed(((it * 100).roundToInt() / 100f)) },
                valueRange = 0.50f..2.00f,
            )

            Spacer(Modifier.height(16.dp))

            // Preserve Pitch Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.preserve_pitch),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(
                            if (preservePitch) R.string.fx_pitch_stays else R.string.fx_pitch_follows,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                IosSwitch(
                    checked = preservePitch,
                    onCheckedChange = {
                        haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                        AppSettings.setPlaybackPreservePitch(it)
                    },
                )
            }

            // Pitch Shifting Slider (when Pitch is Preserved)
            AnimatedVisibility(visible = preservePitch) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.fx_pitch),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val semitones = pitchSemitones.roundToInt()
                        val sign = if (semitones > 0) "+" else ""
                        Text(
                            text = pluralStringResource(R.plurals.fx_semitones, abs(semitones), "$sign$semitones"),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    IosSlider(
                        value = pitchSemitones,
                        onValueChange = { AppSettings.setPlaybackPitchSemitones(it.roundToInt().toFloat()) },
                        valueRange = -12f..12f,
                        steps = 23,
                    )
                }
            }
        }
    }
}

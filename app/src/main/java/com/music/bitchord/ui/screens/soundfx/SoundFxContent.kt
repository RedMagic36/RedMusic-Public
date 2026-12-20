package com.music.bitchord.ui.screens.soundfx

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.screens.settings.SettingsGroup
import com.music.bitchord.ui.screens.settings.SettingsRow

@Composable
fun SoundFxContent(
    modifier: Modifier = Modifier,
) {
    val outputStatus by AudioOutputStatus.current.collectAsStateWithLifecycle()

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        // 8D and reverb run in the same chain as the equaliser, and stop with
        // it when a track reaches the output undecoded. Said here as the
        // equaliser tab says it, or every card below would look active and
        // change nothing you can hear.
        if (!outputStatus.dspAvailable) {
            SettingsGroup(topSpacing = 0.dp) {
                SettingsRow(
                    icon = SfIcons.Warning,
                    title = stringResource(R.string.equalizer_bitstream_title),
                    subtitle = stringResource(R.string.equalizer_bitstream_subtitle),
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        // 1. 8D Audio
        EightDAudioCard()

        Spacer(Modifier.height(10.dp))

        // 2. Reverb
        ReverbCard()

        Spacer(Modifier.height(10.dp))

        // 3. Speed & Pitch
        SpeedPitchCard()

        Spacer(Modifier.height(10.dp))

        // 4. Volume limit
        VolumeCurveCard()

        Spacer(Modifier.height(24.dp))
    }
}

package com.music.bitchord.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics

/**
 * A short haptic feedback fired on liquid-glass interactions — nav-bar tabs,
 * toggles, sliders, glass menu rows. Gated by [AppSettings.liquidGlassHaptics]
 * so the listener can turn it off in Settings, and by the main Haptic feedback
 * switch, which silences every buzz in the app; when either is off the returned
 * lambda is a no-op.
 */
@Composable
fun rememberLiquidGlassHaptics(): () -> Unit {
    val enabled by AppSettings.liquidGlassHaptics.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    return remember(enabled, haptics) {
        {
            if (enabled) {
                haptics.play(Haptic.Select)
            }
        }
    }
}

package com.music.bitchord.ui.haptics

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

@Composable
actual fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}

/**
 * OuterTune-style haptics handler that delegates directly to Android native
 * system view haptic feedback (HapticFeedbackConstants).
 */
actual class Haptics internal constructor(private val view: View) {
    actual fun play(haptic: Haptic) {
        // Keep Plonker's in-app haptic setting authoritative.
        if (!HapticSettings.enabled) return
        play(haptic, 1f)
    }

    fun play(haptic: Haptic, scale: Float) {
        val constant = when (haptic) {
            Haptic.Tick -> HapticFeedbackConstants.CLOCK_TICK
            Haptic.Tap, Haptic.Select -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.ToggleOn, Haptic.ToggleOff -> HapticFeedbackConstants.CONFIRM
            else -> HapticFeedbackConstants.VIRTUAL_KEY
        }
        view.performHapticFeedback(constant)
    }
}

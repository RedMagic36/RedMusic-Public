package com.music.bitchord.ui.haptics

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * OuterTune-style haptics handler: each [Haptic] maps to one native
 * [HapticFeedbackConstants] event and goes through the View's own haptic
 * feedback path. That keeps the feel as a single, system-tuned beat (no
 * multi-pulse waveforms that read as a doubled buzz) and lets the OS apply the
 * user's touch-feedback strength and switch automatically.
 *
 * [appContext] is only used for playback events reported outside a window
 * (headset buttons, notification, watch), where there is no View to delegate
 * to and a single short vibration stands in.
 */
actual class Haptics internal constructor(
    private val view: View?,
    private val appContext: Context?,
) {
    internal constructor(view: View) : this(view, view.context.applicationContext)

    internal constructor(context: Context) : this(null, context.applicationContext)

    actual fun play(haptic: Haptic) {
        // Keep the in-app haptic feedback switch authoritative.
        if (!HapticsSettings.enabled) return
        if (perform(haptic)) PlaybackHapticGate.mark()
    }

    actual fun playPlayback(haptic: Haptic) {
        if (!HapticsSettings.enabled) return
        // The player reports a pause/resume a moment after the control that
        // caused it already buzzed. One haptic per action is the point; a
        // second arriving on top of the first feels like a doubled buzz.
        if (PlaybackHapticGate.recent()) return
        if (perform(haptic)) PlaybackHapticGate.mark()
    }

    private fun perform(haptic: Haptic): Boolean {
        val constant = when (haptic) {
            Haptic.Tick -> HapticFeedbackConstants.CLOCK_TICK
            Haptic.Tap -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Select -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.ToggleOn -> HapticFeedbackConstants.CONFIRM
            Haptic.ToggleOff -> HapticFeedbackConstants.CONFIRM
            Haptic.SkipNext -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.SkipPrevious -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Resume -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Pause -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Expand -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Slam -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.TrackChange -> HapticFeedbackConstants.VIRTUAL_KEY
        }
        val v = view
        if (v != null) return v.performHapticFeedback(constant)
        return fallbackVibrate()
    }

    /**
     * Single short pulse for haptics requested from outside a window, such as
     * [com.music.bitchord.playback.PlaybackService]. Mirrors the system's
     * touch-feedback usage so the OS can scale or mute it with other taps.
     */
    private fun fallbackVibrate(): Boolean {
        val app = appContext ?: return false
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            app.getSystemService(Vibrator::class.java)
        } ?: return false
        if (!vibrator.hasVibrator()) return false
        return runCatching {
            val effect = VibrationEffect.createOneShot(FALLBACK_PULSE_MS, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                TouchVibration.send(vibrator, effect)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect, LEGACY_ATTRIBUTES)
            }
            true
        }.getOrDefault(false)
    }

    private companion object {
        const val FALLBACK_PULSE_MS = 15L

        val LEGACY_ATTRIBUTES: AudioAttributes by lazy {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        }
    }
}

/** When the last haptic was played, so playback events can skip a duplicate. */
private object PlaybackHapticGate {
    private const val WINDOW_MS = 600L

    @Volatile private var lastAt = 0L

    fun mark() {
        lastAt = SystemClock.uptimeMillis()
    }

    fun recent(): Boolean = SystemClock.uptimeMillis() - lastAt < WINDOW_MS
}

/**
 * A handle for code outside a composition, such as the playback service.
 * Cheap to hold; the vibrator is only resolved when a fallback pulse is needed.
 */
fun hapticsFor(context: Context): Haptics = Haptics(context)

/** `val haptics = rememberHaptics()`, then `haptics.play(Haptic.Select)`. */
@Composable
actual fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}

/**
 * Tells the platform this buzz is touch feedback, which is what lets the system
 * scale or mute it alongside every other tap in the OS.
 *
 * Held by an object of its own because [VibrationAttributes] arrived in API 30,
 * so the type is never loaded on an older phone.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object TouchVibration {
    private val attributes: VibrationAttributes = VibrationAttributes.Builder()
        .setUsage(VibrationAttributes.USAGE_TOUCH)
        .build()

    fun send(vibrator: Vibrator, effect: VibrationEffect) {
        vibrator.vibrate(effect, attributes)
    }
}

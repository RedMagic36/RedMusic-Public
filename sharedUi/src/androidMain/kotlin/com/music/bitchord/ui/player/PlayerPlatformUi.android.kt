package com.music.bitchord.ui.player

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.music.bitchord.ui.theme.findWindow
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap

internal actual fun uptimeMillis(): Long = SystemClock.uptimeMillis()

// RenderEffect, API 31+; `Modifier.blur` is a no-op below it.
internal actual val renderEffectBlurSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal actual val supportsLyricStripMarquee: Boolean = true

/**
 * How many [KeepScreenOn] holds each view has, so that one letting go doesn't
 * drop another's: the bedside clock and the lyrics can both be holding the
 * same window. Only touched from effects, which run on the main thread.
 */
private val screenOnHolds = WeakHashMap<View, Int>()

@Composable
internal actual fun KeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        if (!enabled) return@DisposableEffect onDispose { }
        screenOnHolds[view] = (screenOnHolds[view] ?: 0) + 1
        view.keepScreenOn = true
        onDispose {
            val left = (screenOnHolds[view] ?: 1) - 1
            if (left > 0) screenOnHolds[view] = left else screenOnHolds.remove(view)
            view.keepScreenOn = left > 0
        }
    }
}

/**
 * Listens to the proximity sensor only while the page is started: with the
 * screen off there is nothing to darken, and the sensor is one that wakes the
 * phone to report.
 */
@Composable
internal actual fun rememberScreenCovered(): Boolean {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var covered by remember { mutableStateOf(false) }
    DisposableEffect(context, lifecycle) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        if (sensors == null || sensor == null) return@DisposableEffect onDispose { }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val distance = event?.values?.firstOrNull() ?: return
                covered = proximityReadsNear(distance, sensor.maximumRange)
            }

            override fun onAccuracyChanged(changed: Sensor?, accuracy: Int) = Unit
        }
        var listening = false
        val observer = LifecycleEventObserver { owner, _ ->
            val wanted = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (wanted != listening) {
                listening = wanted
                if (wanted) {
                    sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                } else {
                    sensors.unregisterListener(listener)
                    covered = false
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (listening) sensors.unregisterListener(listener)
            covered = false
        }
    }
    return covered
}

@Composable
internal actual fun DarkenWindow(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        val window = if (enabled) findWindow(view) else null
        if (window == null) return@DisposableEffect onDispose { }
        val before = window.attributes.screenBrightness
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
        }
        onDispose {
            window.attributes = window.attributes.apply { screenBrightness = before }
        }
    }
}

@Composable
internal actual fun appLanguageTag(): String {
    val context = LocalContext.current
    return AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
        ?.takeIf { it.isNotBlank() }
        ?: context.resources.configuration.locales.get(0).toLanguageTag()
}

@Composable
internal actual fun is24HourClock(): Boolean =
    android.text.format.DateFormat.is24HourFormat(LocalContext.current)

internal actual fun longDateFormatter(locale: Locale): (Date) -> String {
    // ICU's skeleton gives the locale's own order: "Sunday, November 29",
    // "Sonntag, 29. November", "11月29日星期日".
    val format = android.icu.text.DateFormat.getInstanceForSkeleton("EEEEMMMMd", locale)
    return { date -> format.format(date) }
}

/**
 * Back goes to [onBack] while [enabled], ahead of the sheet the player is drawn
 * in.
 *
 * The BackHandler can't do that on its own. The player is a ModalBottomSheet,
 * and from API 33 the sheet puts its own dismiss straight onto the window's
 * OnBackInvokedDispatcher at PRIORITY_DEFAULT — which is also where the dialog
 * dispatcher that every BackHandler feeds ends up, and at equal priority the
 * platform picks whichever registered last: the sheet's, every time. So on 33+
 * this outranks it with an overlay-priority callback for as long as [enabled]
 * holds, and only that long — otherwise the sheet keeps its own back handling
 * and its predictive-back shrink. Below 33 there is no window dispatcher to
 * outrank and the BackHandler is already the newest callback on the dialog's.
 *
 * Call order is priority order among these: a later call is the one back
 * reaches first while both are enabled.
 */
@Composable
actual fun PlayerBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val view = LocalView.current
        DisposableEffect(view, enabled) {
            val callback = if (enabled) OverlayBack.register(view, onBack) else null
            onDispose { OverlayBack.unregister(view, callback) }
        }
    }
}

/**
 * A back callback that outranks whatever else the window has registered —
 * here, the sheet the player is drawn in. See the call site in
 * [NowPlayingScreen] for why it takes that.
 *
 * Everything that names an `android.window` type lives in this object so those
 * classes, which don't exist below API 33, are only ever *loaded* on a device
 * that has them: the callback comes back as [Any] rather than as the platform
 * interface for the same reason. Gating the calls on [Build.VERSION.SDK_INT]
 * is very likely enough by itself; this way it can't come down to how eagerly
 * a particular runtime resolves a reference it is never going to use.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object OverlayBack {
    /** The registered callback, to hand back to [unregister]; null if it couldn't be. */
    fun register(view: View, onBack: () -> Unit): Any? {
        val dispatcher = view.findOnBackInvokedDispatcher() ?: return null
        val callback = OnBackInvokedCallback { onBack() }
        dispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_OVERLAY,
            callback,
        )
        return callback
    }

    fun unregister(view: View, callback: Any?) {
        if (callback !is OnBackInvokedCallback) return
        view.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(callback)
    }
}

/**
 * A touch drag is the only thing that can move this platform's drawer, and a
 * drag is also how the list inside it scrolls — so a finger that runs out of
 * list has to take the drawer with it. See [PlayerDrawer].
 */
internal actual val drawerFollowsListScroll: Boolean get() = true

internal actual fun DrawScope.clipShiftedDown(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    dy: Float,
    block: DrawScope.() -> Unit,
) {
    clipRect(left = left, top = top, right = right, bottom = bottom) {
        translate(top = dy) { block() }
    }
}

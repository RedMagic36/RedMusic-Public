package com.music.bitchord.ui

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * The one reduce-motion switch every decorative loop reads: on while the app's
 * Reduce animation is, or while the system's Remove animations has the
 * animator scale at 0.
 *
 * Compose's own animations already follow the system scale; the frame loops
 * this app writes by hand (the shimmer, the glows, the moving covers, the
 * playing bars) never saw it, and three menus each read it for themselves.
 * The player gets it as its settings' reduceAnimation (AndroidPlayerHost), so
 * the shared UI honours both without knowing about either. The Reduce
 * animation switch itself still reads and writes [AppSettings.reduceAnimation].
 */
object ReduceMotion {
    private val systemOff = MutableStateFlow(false)

    val enabled: StateFlow<Boolean> =
        combine(AppSettings.reduceAnimation, systemOff) { app, system -> app || system }
            // Unconfined, so the combined value is current the moment either
            // side changes, on whichever thread changed it.
            .stateIn(CoroutineScope(Dispatchers.Unconfined), SharingStarted.Eagerly, AppSettings.reduceAnimation.value)

    /** Reads the system's animator scale now, and again whenever it changes. Once, from the Application. */
    fun watch(context: Context) {
        val resolver = context.applicationContext.contentResolver
        val read = {
            systemOff.value = runCatching {
                Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            }.getOrDefault(false)
        }
        read()
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = read()
            },
        )
    }
}

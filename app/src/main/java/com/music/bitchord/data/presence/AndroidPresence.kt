package com.music.bitchord.data.presence

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.util.UUID

/**
 * Counts this phone toward the live open-app figure while BitChord is on
 * screen. Playing in the background with the app closed does not count.
 * ProcessLifecycleOwner already waits out an activity restart before it
 * reports a stop, so rotating the phone does not read as closing the app.
 */
object AndroidPresence {
    /** Call once from [Application.onCreate], on the main thread. */
    fun install(app: Application) {
        // Scoped to this process rather than stored: the open-app count only
        // needs to tell sessions that are open at the same time apart, and a
        // fresh UUID per launch cannot link one person's launches across
        // restarts. (Ported from BitChord, github.com/kushagrasinghx/BitChord,
        // GPL-3.0.)
        val presence = Presence(PresencePlatform.Android, UUID.randomUUID().toString())
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = presence.setOpen(true)
            override fun onStop(owner: LifecycleOwner) = presence.setOpen(false)
        })
    }
}

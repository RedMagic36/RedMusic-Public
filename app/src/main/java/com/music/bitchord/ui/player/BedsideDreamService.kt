package com.music.bitchord.ui.player

// As in ArchiveTune's screen saver (github.com/rukamori/ArchiveTune, GPL-3.0).

import android.service.dreams.DreamService
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.SleepTimer
import com.music.bitchord.playback.rememberMediaController
import com.music.bitchord.playback.rememberPlayerState
import com.music.bitchord.ui.components.sleepTimerStatus
import com.music.bitchord.ui.theme.BitChordTheme

/**
 * Bedside mode as the phone's screen saver. Picked under Screen saver in the
 * system's display settings, it comes up while the phone charges (or docks, as
 * the reader sets it there) with the same clock, track and controls as the one
 * opened from the player, its Night dim included.
 *
 * Interactive, so its controls take taps. The ✕, a swipe down or back ends it
 * and wakes the phone.
 *
 * A dream is not an activity: nothing gives its view a lifecycle or a place to
 * save state, both of which Compose looks for up the view tree. The service is
 * both itself, created with the dream, started once its window is up, resumed
 * while it is dreaming.
 */
class BedsideDreamService : DreamService(), LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = true
        isFullscreen = true
        setContentView(
            ComposeView(this).apply {
                setViewTreeLifecycleOwner(this@BedsideDreamService)
                setViewTreeSavedStateRegistryOwner(this@BedsideDreamService)
                setContent {
                    BitChordTheme(darkTheme = true) {
                        BedsideDream(onDismiss = { finish() })
                    }
                }
            },
        )
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onDreamingStopped() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onDetachedFromWindow()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }
}

/**
 * The player's Bedside mode, on its own controller. The party rules are the
 * app's: skipping is the host's while they hold the controls, and play/pause
 * waits for a party that is itself paused. There is no notice strip here to
 * say why, so a refused tap just does nothing.
 */
@Composable
private fun BedsideDream(onDismiss: () -> Unit) {
    val controller = rememberMediaController()
    val player = rememberPlayerState(controller)
    val party by ListenTogether.state.collectAsStateWithLifecycle()
    val dimmed by AppSettings.bedsideDimmed.collectAsStateWithLifecycle()
    BedsideMode(
        visible = true,
        song = player.song,
        isPlaying = player.isPlaying,
        sleepTimerStatus = { sleepTimerStatus() },
        onPlayPause = {
            controller?.let { c ->
                val now = ListenTogether.state.value
                when {
                    now.controlsLocked && !now.playback.isPlaying && !c.isPlaying -> Unit
                    c.isPlaying -> c.pause()
                    else -> c.play()
                }
            }
        },
        onPrevious = { if (!ListenTogether.state.value.controlsLocked) controller?.seekToPrevious() },
        onNext = { if (!ListenTogether.state.value.controlsLocked) controller?.seekToNextMediaItem() },
        onDismiss = onDismiss,
        onStartSleepTimer = { SleepTimer.start(30) },
        onCancelSleepTimer = { SleepTimer.cancel() },
        controlsLocked = party.controlsLocked,
        dimmed = dimmed,
        onDimmedChange = AppSettings::setBedsideDimmed,
    )
}

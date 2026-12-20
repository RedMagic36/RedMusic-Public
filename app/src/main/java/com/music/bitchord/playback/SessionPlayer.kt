package com.music.bitchord.playback

import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.playback.audio.bitperfect.DacVolume
import com.music.bitchord.playback.cast.CastSink
import com.music.bitchord.playback.cast.RemoteSpeaker
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.roundToInt

/**
 * What the MediaSession, and so every control surface, actually talks to.
 *
 * Two behaviours are grafted onto the player here rather than left to
 * ExoPlayer's defaults:
 *
 * **Back restarts the track.** ExoPlayer already implements
 * restart-then-skip in [Player.seekToPrevious], gated on
 * `maxSeekToPreviousPosition`. External surfaces don't use it:
 * [DefaultMediaNotificationProvider] binds its previous button to
 * `COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM`, which skips unconditionally. So
 * that command is redirected rather than left to behave differently
 * depending on which back button was pressed.
 *
 * **A skip cancels the crossfade.** Blending is for a track running out,
 * not for one being changed: told to move on, the listener wants the song
 * they were on to stop, not to keep playing over the one they asked for.
 * So every skip tells [CrossfadeController] to drop whatever is in flight
 * and then moves the queue plainly.
 *
 * Transport command availability follows the underlying player. The one
 * consequence is the first track of a queue, where ExoPlayer withholds
 * `COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM` for want of a previous item: back
 * stays inert on those surfaces, exactly as it already was. In the app it
 * restarts, since that path asks for `COMMAND_SEEK_TO_PREVIOUS`.
 */
internal class SessionPlayer(
    player: Player,
    private val crossfade: CrossfadeController,
    /**
     * Reports that what just came through here was the *user's* doing.
     *
     * This wrapper is the door every external surface knocks on — the
     * app, the notification, a headset button, Android Auto — while the
     * service's own programmatic moves go straight to the ExoPlayer
     * underneath it. That asymmetry is the whole reason a party can tell
     * a listener's action from its own corrections. See [PartySync].
     */
    private val onUserIntent: () -> Unit,
    /** @see PartySync.shouldDeferPlay */
    private val deferPlayToParty: () -> Boolean,
    /** @see PartySync.onLockedTransport */
    private val lockedTransport: (Boolean) -> Boolean,
    /** Cast or the watch, whichever is the speaker — its clock is what this reports. */
    private val cast: RemoteSpeaker,
    private val shouldBlockPlay: () -> Boolean = { false },
    /** The lock-screen lyrics of ColorOS and OxygenOS, see [ColorOsLyrics]; null elsewhere. */
    private val lyricInfo: () -> String? = { null },
    /** Whether a version swap is blending the song into another cut of it; see [VersionAudioSynchronizer]. */
    private val versionSwapActive: () -> Boolean = { false },
    /**
     * Something was refused because the party's host holds the controls: the
     * surface that asked, a car above all, is told why. See [CarMessages.partyLocked].
     */
    private val onLockedRefusal: () -> Unit = {},
    private val getSubtitle: () -> String?,
) : ForwardingPlayer(player), CastSink {

    // The listeners registered through this wrapper, kept so the receiver's
    // changes can be announced to them. The phone's own player never
    // announces them — it is paused, and as far as it knows nothing is
    // happening.
    private val listeners = CopyOnWriteArraySet<Player.Listener>()
    private var reportedPlayWhenReady = false
    private var reportedPlaybackState = Player.STATE_IDLE
    private var reportedIsPlaying = false

    /** The listener's pause while it fades out, see [PauseFade] and [mayEasePause]. */
    private val handler = Handler(player.applicationLooper)
    private val fade = PauseFade(
        player = player,
        allowed = ::mayEasePause,
        now = SystemClock::uptimeMillis,
        post = { step, delayMs -> handler.postDelayed(step, delayMs) },
        unpost = handler::removeCallbacks,
    )

    init {
        cast.sink = this
    }

    /**
     * Whether a pause may be eased out now: only on this phone's own output,
     * with the volume to itself, and outside a party.
     */
    private fun mayEasePause(): Boolean =
        // A receiver or the watch pauses on its own clock, and no gain reaches
        // the samples on direct USB or bit-perfect output.
        !cast.active && !dac && !BitPerfectOutput.status.value.active &&
            // A party's pause has to land for everyone on the same instant.
            !ListenTogether.state.value.inParty &&
            // A blend, a version swap or the sleep timer's own fade has the volume.
            !crossfade.isTransitioning() && !versionSwapActive() && !SleepFade.running

    private companion object {
        val CAST_DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMinVolume(0)
            .setMaxVolume(100)
            .build()

        /** A hardware key press, as a share of the receiver's range. */
        const val VOLUME_STEP = 0.05f

        /**
         * A DAC on direct USB output, whose volume is its own hardware
         * attenuator: remote, as far as Android's volume keys are
         * concerned, since the music stream no longer reaches it.
         */
        val DAC_DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMinVolume(0)
            .setMaxVolume(100)
            .build()

        val DEVICE_VOLUME_COMMANDS = intArrayOf(
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        )
    }

    /** The DAC's own volume stands in for the device's, unless a receiver is the speaker. */
    private val dac: Boolean get() = !cast.active && DacVolume.level.value != null

    private fun dacVolume(): Int = ((DacVolume.level.value ?: 0f) * 100).roundToInt()

    // Media3 gives a remote route a fixed volume unless the adjustment
    // commands are on offer, even though the setters below are implemented.
    // So a receiver, the watch or a DAC lists them itself.
    private val hasRemoteVolume: Boolean get() = cast.active || dac

    override fun getAvailableCommands(): Player.Commands =
        if (hasRemoteVolume) super.getAvailableCommands().buildUpon().addAll(*DEVICE_VOLUME_COMMANDS).build()
        else super.getAvailableCommands()

    override fun isCommandAvailable(command: Int): Boolean =
        (hasRemoteVolume && command in DEVICE_VOLUME_COMMANDS) || super.isCommandAvailable(command)

    /**
     * The DAC volume came or went ([routeChanged]), or moved. Told by the
     * service, since this wrapper is replaced at every handoff.
     */
    fun onDacVolumeChanged(routeChanged: Boolean) {
        if (cast.active) return
        if (routeChanged) {
            onRemoteRouteChanged()
        } else {
            onRemoteVolumeChanged()
        }
    }

    override fun addListener(listener: Player.Listener) {
        listeners += listener
        super.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners -= listener
        super.removeListener(listener)
    }

    // While a receiver is the speaker the phone's player is paused and its
    // clock is stale, so everything that describes playback is the
    // receiver's. The queue, the metadata and the commands stay the
    // phone's. A pause still fading out is reported as made.
    override fun getPlayWhenReady() = when {
        cast.active -> cast.playWhenReady
        fade.running -> false
        else -> super.getPlayWhenReady()
    }

    override fun isPlaying() = when {
        cast.active -> cast.isPlaying
        fade.running -> false
        else -> super.isPlaying()
    }

    override fun getPlaybackState() = if (cast.active) cast.playbackState else super.getPlaybackState()

    // During a loop mix the song loops and follows the tempo ramp, so its
    // playhead is the mix's own, not the player's: the seek bar, the
    // lyrics and every controller read it here. A pause still fading out
    // holds it where the pause was asked for.
    override fun getCurrentPosition() =
        if (cast.active) cast.positionMs else crossfade.loopPositionMs() ?: fade.heldAtMs ?: super.getCurrentPosition()

    override fun getContentPosition() =
        if (cast.active) cast.positionMs else crossfade.loopPositionMs() ?: fade.heldAtMs ?: super.getContentPosition()

    private var lastMixPositionMs = C.TIME_UNSET

    /**
     * Re-anchors every controller on the loop mix's playhead. A wrap is a
     * deliberate jump back, announced as one (the lyrics follow it); a
     * re-anchor through the ramp is reported moving forward, so nothing
     * reads it as a seek.
     */
    fun announceMixPosition(wrapped: Boolean) {
        val now = currentPosition
        val before = if (wrapped && lastMixPositionMs != C.TIME_UNSET) lastMixPositionMs else (now - 1).coerceAtLeast(0L)
        lastMixPositionMs = now
        announceJump(from = before, to = now)
    }

    /**
     * Puts every controller back on where the playhead really is, after a
     * move [locked] turned away.
     *
     * Turning it away is not enough on its own. A Media3 controller draws a
     * seek or a skip the moment it asks for one, before the session has
     * answered, and keeps drawing it until the session says otherwise. A
     * refused move changes nothing here, so nothing said otherwise until the
     * session's periodic position update came round three seconds later and
     * the handle sprang back: the seek that undoes itself after three
     * seconds, on the app, the notification and Android Auto alike. Announced
     * at once instead, so it never appears to have worked.
     */
    private fun refuse() {
        val now = currentPosition
        announceJump(from = now, to = now)
    }

    /** Tells every controller the playhead is at [to], having come from [from]. */
    private fun announceJump(from: Long, to: Long) {
        fun info(position: Long) = Player.PositionInfo(
            null,
            currentMediaItemIndex,
            currentMediaItem,
            null,
            currentPeriodIndex,
            position,
            position,
            C.INDEX_UNSET,
            C.INDEX_UNSET,
        )
        val old = info(from)
        val new = info(to)
        listeners.forEach { it.onPositionDiscontinuity(old, new, Player.DISCONTINUITY_REASON_INTERNAL) }
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_POSITION_DISCONTINUITY).build())
        listeners.forEach { it.onEvents(this, events) }
    }

    override fun getBufferedPosition() = if (cast.active) cast.positionMs else super.getBufferedPosition()

    override fun getContentBufferedPosition() =
        if (cast.active) cast.positionMs else super.getContentBufferedPosition()

    override fun getDuration(): Long =
        if (cast.active && cast.durationMs != C.TIME_UNSET) cast.durationMs else super.getDuration()

    override fun getContentDuration(): Long =
        if (cast.active && cast.durationMs != C.TIME_UNSET) cast.durationMs else super.getContentDuration()

    // The receiver is a remote output with a volume of its own, which is
    // what makes the hardware keys move it instead of the phone's.
    override fun getDeviceInfo(): DeviceInfo = when {
        cast.active -> CAST_DEVICE
        dac -> DAC_DEVICE
        else -> super.getDeviceInfo()
    }

    override fun getDeviceVolume(): Int = when {
        cast.active -> cast.deviceVolume
        dac -> dacVolume()
        else -> super.getDeviceVolume()
    }

    override fun isDeviceMuted(): Boolean = if (cast.active || dac) false else super.isDeviceMuted()

    override fun setDeviceVolume(volume: Int, flags: Int) {
        when {
            cast.active -> cast.setVolume(volume / 100f)
            dac -> DacVolume.set(volume / 100f)
            else -> super.setDeviceVolume(volume, flags)
        }
    }

    @Suppress("DEPRECATION")
    override fun setDeviceVolume(volume: Int) {
        when {
            cast.active -> cast.setVolume(volume / 100f)
            dac -> DacVolume.set(volume / 100f)
            else -> super.setDeviceVolume(volume)
        }
    }

    override fun increaseDeviceVolume(flags: Int) {
        when {
            cast.active -> nudgeReceiverVolume(+VOLUME_STEP)
            dac -> DacVolume.step(+1)
            else -> super.increaseDeviceVolume(flags)
        }
    }

    @Suppress("DEPRECATION")
    override fun increaseDeviceVolume() {
        when {
            cast.active -> nudgeReceiverVolume(+VOLUME_STEP)
            dac -> DacVolume.step(+1)
            else -> super.increaseDeviceVolume()
        }
    }

    override fun decreaseDeviceVolume(flags: Int) {
        when {
            cast.active -> nudgeReceiverVolume(-VOLUME_STEP)
            dac -> DacVolume.step(-1)
            else -> super.decreaseDeviceVolume(flags)
        }
    }

    @Suppress("DEPRECATION")
    override fun decreaseDeviceVolume() {
        when {
            cast.active -> nudgeReceiverVolume(-VOLUME_STEP)
            dac -> DacVolume.step(-1)
            else -> super.decreaseDeviceVolume()
        }
    }

    override fun setDeviceMuted(muted: Boolean, flags: Int) {
        if (!cast.active && !dac) super.setDeviceMuted(muted, flags)
    }

    @Suppress("DEPRECATION")
    override fun setDeviceMuted(muted: Boolean) {
        if (!cast.active && !dac) super.setDeviceMuted(muted)
    }

    private fun nudgeReceiverVolume(delta: Float) =
        cast.setVolume(cast.deviceVolume / 100f + delta)

    override fun onRemotePlaybackChanged() {
        val flags = FlagSet.Builder()
        val playWhenReady = getPlayWhenReady()
        val state = getPlaybackState()
        val playing = isPlaying()
        if (playWhenReady != reportedPlayWhenReady) {
            reportedPlayWhenReady = playWhenReady
            flags.add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
            listeners.forEach {
                it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            }
        }
        if (state != reportedPlaybackState) {
            reportedPlaybackState = state
            flags.add(Player.EVENT_PLAYBACK_STATE_CHANGED)
            listeners.forEach { it.onPlaybackStateChanged(state) }
        }
        if (playing != reportedIsPlaying) {
            reportedIsPlaying = playing
            flags.add(Player.EVENT_IS_PLAYING_CHANGED)
            listeners.forEach { it.onIsPlayingChanged(playing) }
        }
        // Always: a controller extrapolates the position from the last one
        // it was given, and has to be re-anchored whenever the receiver
        // has been seeked, stalled or resumed.
        flags.add(Player.EVENT_POSITION_DISCONTINUITY)
        val position = Player.PositionInfo(
            null,
            currentMediaItemIndex,
            currentMediaItem,
            null,
            currentPeriodIndex,
            currentPosition,
            contentPosition,
            C.INDEX_UNSET,
            C.INDEX_UNSET,
        )
        listeners.forEach {
            it.onPositionDiscontinuity(position, position, Player.DISCONTINUITY_REASON_INTERNAL)
        }
        val events = Player.Events(flags.build())
        listeners.forEach { it.onEvents(this, events) }
    }

    override fun onRemoteRouteChanged() {
        // The volume commands first: Media3 builds the route's volume
        // control from them when it hears the device changed.
        val commands = availableCommands
        listeners.forEach { it.onAvailableCommandsChanged(commands) }
        val info = getDeviceInfo()
        listeners.forEach { it.onDeviceInfoChanged(info) }
        val events = Player.Events(
            FlagSet.Builder()
                .add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
                .add(Player.EVENT_DEVICE_INFO_CHANGED)
                .build()
        )
        listeners.forEach { it.onEvents(this, events) }
        onRemoteVolumeChanged()
    }

    override fun onRemoteVolumeChanged() {
        val volume = getDeviceVolume()
        val muted = isDeviceMuted()
        listeners.forEach { it.onDeviceVolumeChanged(volume, muted) }
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_DEVICE_VOLUME_CHANGED).build())
        listeners.forEach { it.onEvents(this, events) }
    }

    /** Back, on a receiver: restart past the first seconds, else the previous track. */
    private fun castPrevious() {
        if (cast.positionMs > wrappedPlayer.maxSeekToPreviousPosition || !wrappedPlayer.hasPreviousMediaItem()) {
            cast.seekTo(0L)
        } else {
            wrappedPlayer.seekToPreviousMediaItem()
        }
    }

    /**
     * Whether this device is a listener in a party its host has taken
     * control of — see [ListenTogether.State.controlsLocked].
     *
     * Checked here, at the door, rather than only in the app: the
     * notification, a headset button and Android Auto all arrive through
     * this wrapper too, and a listener who can skip the party's track from
     * their lock screen is not restricted at all.
     *
     * What this is not is the enforcement. The server refuses these actions
     * from a listener independently; this is what stops a surface from
     * appearing to work and then being silently overruled.
     */
    private fun locked(): Boolean = ListenTogether.state.value.controlsLocked

    /** [locked], for an action being refused: the surface that asked hears why. */
    private fun refused(): Boolean = locked().also { if (it) onLockedRefusal() }

    /** A locked play while the host has paused does nothing here; say so, as the phone does. */
    private fun explainLockedPlay() {
        if (locked() && !ListenTogether.state.value.playback.isPlaying) onLockedRefusal()
    }

    override fun play() {
        if (shouldBlockPlay()) return
        // Locked, this plays only here — the party carries on untouched and
        // this device rejoins it wherever it has got to. See
        // [PartySync.onLockedTransport], which owns that catch-up.
        if (lockedTransport(true)) {
            explainLockedPlay()
            return
        }
        onUserIntent()
        // Held back only when a party will schedule the start for everyone
        // at once — see [PartySync.shouldDeferPlay], which starts the player
        // itself on the party's instant, and starts it anyway if the party
        // never answers. Outside a party this is an ordinary play().
        if (deferPlayToParty()) return
        if (cast.active) {
            cast.play()
            return
        }
        // Play while a pause is still fading takes the pause back.
        takeBackPause()
        super.play()
    }

    /** Eased out, see [PauseFade], whenever [mayEasePause] allows; made at once otherwise. */
    override fun pause() = pause(eased = true)

    /**
     * A pause that is never eased out: the sleep timer's, whose "after this
     * song" lands just as the next one starts, which a fade would let be heard.
     */
    fun pauseNow() = pause(eased = false)

    private fun pause(eased: Boolean) {
        if (lockedTransport(false)) return
        onUserIntent()
        if (cast.active) {
            cast.pause()
            return
        }
        if (eased && easePause()) return
        fade.land()
        super.pause()
    }

    // Not blocked when locked: stopping is this device going quiet, which
    // is the listener's own business, and the lifecycle paths that call it
    // are not asking to move the party. A pause still fading lands first, or
    // the player would stop still meaning to play.
    override fun stop() {
        fade.land()
        if (locked()) { super.stop(); return }
        onUserIntent()
        super.stop()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady && shouldBlockPlay()) return
        if (lockedTransport(playWhenReady)) {
            if (playWhenReady) explainLockedPlay()
            return
        }
        onUserIntent()
        if (playWhenReady && deferPlayToParty()) return
        if (cast.active) {
            if (playWhenReady) cast.play() else cast.pause()
            return
        }
        if (!playWhenReady && easePause()) return
        if (playWhenReady) takeBackPause()
        super.setPlayWhenReady(playWhenReady)
    }

    /**
     * Starts easing the listener's pause out, and tells every controller it
     * has been made. True too while one is fading already: a second pause is
     * the same pause. False when it can't be eased, and is made at once.
     */
    private fun easePause(): Boolean {
        if (fade.running) return true
        if (!fade.start()) return false
        announcePause()
        return true
    }

    /** Play while a pause fades: the song never stopped, and every controller is told it plays on. */
    private fun takeBackPause() {
        val held = fade.heldAtMs ?: return
        fade.cancel()
        announcePause()
        announceJump(from = held, to = currentPosition)
    }

    /**
     * Lands a pause that is still fading, at once. For the service, before it
     * reads the player's state to carry over to a new player, or lets it go.
     */
    fun landPause() = fade.land()

    /**
     * Tells every controller the pause was made, or taken back, ahead of the
     * player underneath, which plays on while the pause fades.
     */
    private fun announcePause() {
        val playWhenReady = getPlayWhenReady()
        val playing = isPlaying()
        listeners.forEach {
            it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        }
        listeners.forEach { it.onIsPlayingChanged(playing) }
        val flags = FlagSet.Builder()
            .add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
            .add(Player.EVENT_IS_PLAYING_CHANGED)
            .build()
        val events = Player.Events(flags)
        listeners.forEach { it.onEvents(this, events) }
    }

    /**
     * Any other move from outside: a seek, a skip, a change to the queue. A
     * pause still fading lands first, so the move acts on a paused player, as
     * it always did.
     */
    private fun onUserMove() {
        fade.land()
        onUserIntent()
    }

    // The playhead belongs to the party while locked: it goes where the
    // host puts it, and a local seek would only be dragged back by the next
    // reconcile anyway.
    override fun seekTo(positionMs: Long) {
        if (refused()) return refuse()
        onUserMove()
        if (cast.active) {
            cast.seekTo(positionMs)
            return
        }
        super.seekTo(positionMs)
    }

    override fun seekBack() {
        if (refused()) return refuse()
        onUserMove()
        if (cast.active) {
            cast.seekTo(cast.positionMs - seekBackIncrement)
            return
        }
        super.seekBack()
    }

    override fun seekForward() {
        if (refused()) return refuse()
        onUserMove()
        if (cast.active) {
            cast.seekTo(cast.positionMs + seekForwardIncrement)
            return
        }
        super.seekForward()
    }

    override fun seekToPrevious() {
        if (refused()) return refuse()
        onUserMove()
        if (cast.active) {
            castPrevious()
            return
        }
        super.seekToPrevious()
    }

    override fun seekToDefaultPosition() {
        if (refused()) return refuse()
        onUserMove()
        if (cast.active) {
            cast.seekTo(0L)
            return
        }
        super.seekToDefaultPosition()
    }

    // The watch's "skip to" arrives here. It is a queue jump like any other,
    // so it takes the same route as [seekTo] with an index: the crossfade is
    // told, the receiver is asked when it has the track, and a later row goes
    // through the one jump plan instead of straight to the player.
    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        val onReceiver = cast.active && mediaItemIndex == wrappedPlayer.currentMediaItemIndex
        // The receiver takes a real position; "wherever this item starts" is 0 for it.
        seekTo(mediaItemIndex, if (onReceiver) 0L else C.TIME_UNSET)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        if (refused()) return
        onUserMove()
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ) {
        if (refused()) return
        onUserMove()
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    // Every other way the running order can change from outside: Play next,
    // Add to queue, removing a row, dragging one. None of these move the
    // playhead, so before they were reported the party's copy of the queue
    // silently went stale and only caught up at the next track change.
    //
    // All refused while locked: the queue is what plays next, so a listener
    // who can reorder it is still choosing the music.
    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
        if (refused()) return
        onUserMove()
        super.addMediaItems(index, mediaItems)
    }

    override fun addMediaItems(mediaItems: List<MediaItem>) {
        if (refused()) return
        onUserMove()
        super.addMediaItems(mediaItems)
    }

    override fun removeMediaItem(index: Int) {
        if (refused()) return
        onUserMove()
        super.removeMediaItem(index)
    }

    override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
        if (refused()) return
        onUserMove()
        super.removeMediaItems(fromIndex, toIndex)
    }

    override fun moveMediaItem(currentIndex: Int, newIndex: Int) {
        if (refused()) return
        onUserMove()
        super.moveMediaItem(currentIndex, newIndex)
    }

    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {
        if (refused()) return
        onUserMove()
        super.moveMediaItems(fromIndex, toIndex, newIndex)
    }

    override fun replaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ) {
        if (refused()) return
        onUserMove()
        super.replaceMediaItems(fromIndex, toIndex, mediaItems)
    }

    override fun clearMediaItems() {
        if (refused()) return
        onUserMove()
        super.clearMediaItems()
    }

    override fun getMediaMetadata(): MediaMetadata {
        val base = wrappedPlayer.mediaMetadata
        // Nothing queued, nothing to caption: the last track's line stays with it.
        val subtitle = getSubtitle()?.takeUnless { it.isBlank() }?.takeIf { wrappedPlayer.currentMediaItem != null }
        val lyrics = lyricInfo()
        if (subtitle == null && lyrics == null) return base
        return base.buildUpon().apply {
            if (subtitle != null) setSubtitle(subtitle)
            if (lyrics != null) {
                setExtras(Bundle(base.extras ?: Bundle.EMPTY).apply { putString(ColorOsLyrics.KEY, lyrics) })
                // MediaMetadata.equals weighs extras by their presence alone,
                // so the session would never republish a sheet that changed by
                // itself. The station field, which nothing shows and the
                // platform session is never sent, carries a fingerprint of it.
                setStation(ColorOsLyrics.fingerprint(lyrics))
            }
        }.build()
    }

    /**
     * The metadata changed while the item stayed: the lock-screen lyrics came
     * in. Told by the service, since this wrapper is replaced at every handoff.
     */
    fun announceMediaMetadata() {
        val metadata = mediaMetadata
        listeners.forEach { it.onMediaMetadataChanged(metadata) }
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build())
        listeners.forEach { it.onEvents(this, events) }
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (refused()) return refuse()
        onUserMove()
        crossfade.onSkipRequested()
        if (mediaItemIndex !in 0 until wrappedPlayer.mediaItemCount) return
        // The track already on the receiver: a position in it is the
        // receiver's to seek, not the paused phone's.
        if (cast.active && mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
            cast.seekTo(positionMs)
            return
        }
        if (mediaItemIndex <= wrappedPlayer.currentMediaItemIndex) {
            wrappedPlayer.seekTo(mediaItemIndex, positionMs)
            return
        }
        // A direct choice of a later queue row bypasses items between
        // current and target (and an AutoPlay row, even the next one,
        // becomes the new context). The in-app queue tap lands here too (as a
        // controller seek), so the notification, Auto, Wear and the app
        // all follow the one plan in [QueueTimeline.computeJumpOrder] —
        // in particular, bypassed USER_QUEUE rows are re-pinned after the
        // target rather than left behind the playhead, where
        // [QueueCoordinator.consumePlayedUserQueue] would delete them.
        QueueCoordinator.jumpToQueueItem(
            wrappedPlayer,
            mediaItemIndex,
            positionMs = positionMs,
            play = false,
        )
    }

    override fun seekToPreviousMediaItem() {
        if (refused()) return refuse()
        onUserMove()
        crossfade.onSkipRequested()
        if (cast.active) {
            castPrevious()
            return
        }
        wrappedPlayer.seekToPrevious()
    }

    override fun seekToNextMediaItem() {
        if (refused()) return refuse()
        onUserMove()
        crossfade.onSkipRequested()
        wrappedPlayer.seekToNextMediaItem()
    }

    override fun seekToNext() {
        if (refused()) return refuse()
        onUserMove()
        crossfade.onSkipRequested()
        wrappedPlayer.seekToNext()
    }
}

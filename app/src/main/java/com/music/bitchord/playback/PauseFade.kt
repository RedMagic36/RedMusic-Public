package com.music.bitchord.playback

import androidx.media3.common.Player

/**
 * A pause the listener asked for, eased out over [LENGTH_MS] instead of cut
 * off mid-note.
 *
 * The pause is theirs the moment they ask: [SessionPlayer] tells every
 * controller the player has paused and holds the seek bar where it was, so the
 * button turns over at once and a second press means play. Underneath, the
 * player keeps going while its volume falls, pauses for real at the bottom, and
 * is put back to the level it had, ready for the next play.
 *
 * Whatever would make the fade wrong lands the pause at once instead: the track
 * changing under it (the queue ran on, or repeat came round), a move the
 * listener made, or the fade no longer being [allowed]. A pause that something
 * else made, such as a call taking audio focus, ends the fade where it is.
 *
 * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3),
 * and the held seek bar from Mochy (https://github.com/realidkroo/Mochy-Music, GNU GPL v3).
 */
internal class PauseFade(
    private val player: Player,
    /** Whether a pause may be eased out now; asked as it starts and at every step. */
    private val allowed: () -> Boolean,
    /** Milliseconds on a clock that never goes back. */
    private val now: () -> Long,
    /** Runs a step on the player's thread after a delay in ms. */
    private val post: (Runnable, Long) -> Unit,
    /** Takes back a step that was posted and has not run. */
    private val unpost: (Runnable) -> Unit,
) {
    private val step = Runnable { step() }
    private var from = 1f
    private var startedAt = 0L
    private var song: String? = null

    /** Where the pause was asked for, while it fades: what every controller is shown. */
    var heldAtMs: Long? = null
        private set

    val running: Boolean get() = heldAtMs != null

    /**
     * Begins easing a pause out. False when none can start: the player is not
     * playing or is silent already, the fade is not [allowed], or one is
     * fading now. The caller then pauses at once, or, for the last, leaves the
     * pause already under way alone.
     */
    fun start(): Boolean {
        if (running || !player.isPlaying || player.volume <= 0f || !allowed()) return false
        from = player.volume
        startedAt = now()
        song = player.currentMediaItem?.mediaId
        heldAtMs = player.currentPosition
        post(step, STEP_MS)
        return true
    }

    /** Play while it fades: the volume goes back and the song carries on. */
    fun cancel() {
        if (running) finish(pause = false)
    }

    /** Lands a pause that is still fading, at once. */
    fun land() {
        if (running) finish(pause = true)
    }

    private fun step() {
        val held = heldAtMs ?: return
        val elapsed = now() - startedAt
        when {
            // Paused by something else, such as audio focus or a cable pulled:
            // already where the fade was going.
            !player.playWhenReady -> finish(pause = false)
            // The queue ran on or repeat came round, or a blend, a receiver or
            // the sleep timer took over: no longer a fade of this song.
            player.currentMediaItem?.mediaId != song || player.currentPosition < held || !allowed() ->
                finish(pause = true)
            elapsed >= LENGTH_MS -> finish(pause = true)
            else -> {
                player.volume = from * gain(elapsed)
                post(step, STEP_MS)
            }
        }
    }

    private fun finish(pause: Boolean) {
        unpost(step)
        // Cleared first: the pause below is announced to every controller from
        // inside the call, and what they read back has to be the player's own.
        heldAtMs = null
        // Paused before the volume goes back, which would otherwise be heard.
        if (pause) player.pause()
        player.volume = from
    }

    companion object {
        const val LENGTH_MS = 400L
        const val STEP_MS = 16L

        /**
         * The level [elapsedMs] into the fade: the square of what is left, so
         * it falls away quickly at first and tapers into silence, instead of
         * hanging near full and dropping off at the end.
         */
        fun gain(elapsedMs: Long): Float {
            val left = 1f - (elapsedMs.toFloat() / LENGTH_MS).coerceIn(0f, 1f)
            return left * left
        }
    }
}

package com.music.bitchord.playback

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/**
 * The lyric line under the notification's title.
 *
 * Synced lyrics for the playing track are looked up once per track ([load]),
 * from the file itself for a local one and the lyrics sources otherwise, and
 * while it plays a half-second ticker puts the line being sung into the
 * session's subtitle, or the artist between lines and when there are none.
 * The loop mix reads its playhead ([loopPositionMs]) while one is running,
 * since that, not the player's position, is what is being heard. In a car
 * ([inCar]) the subtitle is always the artist.
 *
 * Also the loop mix's own lookup ([loopMixLyrics]), which plans a song's
 * instrumental stretches from when its lines are sung, and the lock-screen
 * lyrics of OPPO, OnePlus and realme phones ([colorOsLyricInfo]), for those
 * who switched them on.
 */
internal class ServiceLyrics(
    private val context: Context,
    private val scope: CoroutineScope,
    private val player: () -> ExoPlayer?,
    private val loopPositionMs: () -> Long?,
    private val setSessionExtras: (android.os.Bundle) -> Unit = {},
    /** The lock-screen lyrics changed: the session should read its metadata again. */
    private val onColorOsLyricsChanged: () -> Unit = {},
    /** Whether the phone is in a car; see [CarConnection]. */
    private val inCar: () -> Boolean = { false },
) {
    private var serviceLyricsJob: Job? = null
    private var serviceLyrics: List<LyricLine>? = null
    /** The song [serviceLyrics] belong to: the previous track's lines never time against the next one. */
    private var serviceLyricsFor: String? = null
    /** What the session's subtitle last said, so an unchanged line is not re-sent. */
    var lastPublishedSubtitle: String? = null
        private set
    private var lyricsTickerJob: Job? = null
    private var originLyricsTickerJob: Job? = null
    private var currentOriginOsExtras: android.os.Bundle? = null

    /** Lock-screen lyrics on ColorOS and OxygenOS, and null on every other phone. See [ColorOsLyrics]. */
    private val colorOs: ColorOsLyrics? = if (ColorOsLyrics.isSupportedDevice()) ColorOsLyrics() else null

    /** The track whose lock-screen lyrics came from the player screen, which outrank this class's own lookup. */
    private var colorOsFromPlayer: ColorOsLyrics.Token? = null

    init {
        if (colorOs != null) {
            // What the player screen shows, a source picked there by hand
            // included, is what the lock screen shows too.
            scope.launch(Dispatchers.Main) {
                OriginOsMusicCard.playerLyrics.collect { takePlayerLyrics(it) }
            }
            // The lyrics are kept either way, so the switch only has to have
            // the session read its metadata again, with or without them.
            scope.launch(Dispatchers.Main) {
                AppSettings.colorOsLockScreenLyrics.drop(1).collect { onColorOsLyricsChanged() }
            }
        }
        if (OriginOsMusicCard.isSupportedDevice()) {
            scope.launch {
                OriginOsMusicCard.playerLyrics.collectLatest { playerLrc ->
                    if (playerLrc == null) return@collectLatest
                    val currentSong = player()?.currentMediaItem?.toSong() ?: return@collectLatest
                    val trackKey = OriginOsMusicCard.trackKeyOf(currentSong)
                    if (playerLrc.trackKey != trackKey) return@collectLatest
                    delay(OriginOsMusicCard.PLAYER_LYRICS_SETTLE_MS)
                    val lrc = OriginOsMusicCard.lrcOf(playerLrc.lines) ?: return@collectLatest
                    val mediaId = player()?.currentMediaItem?.mediaId ?: return@collectLatest
                    val extras = OriginOsMusicCard.lyricsExtras(mediaId, lrc)
                    currentOriginOsExtras = extras
                    withContext(Dispatchers.Main) {
                        setSessionExtras(extras)
                    }
                }
            }
        }
    }

    /**
     * A track's synced lyrics for the loop mix, which lets a loop be vouched
     * instrumental by when its lines are sung rather than by the vocal model.
     * Only with synced lyrics switched on, and never for longer than
     * [LOOP_MIX_LYRICS_TIMEOUT_MS]: the mask stands in for whatever doesn't come.
     */
    suspend fun loopMixLyrics(item: MediaItem, durationMs: Long): List<LyricLine>? {
        if (!AppSettings.syncedLyrics.value) return null
        val song = item.toSong()
        return kotlinx.coroutines.withTimeoutOrNull(LOOP_MIX_LYRICS_TIMEOUT_MS) {
            song.localUri?.let { EmbeddedLyrics.forUri(context, it) }
                ?: LyricsRepository.lyrics(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    durationMs = durationMs,
                    album = song.albumName,
                    sources = AppSettings.lyricsSources.value,
                    order = AppSettings.lyricsSourceOrder.value,
                )?.lines
        }
    }

    fun load() {
        val currentSong = player()?.currentMediaItem?.toSong() ?: run {
            serviceLyrics = null
            stopTicker()
            colorOs?.clear()
            return
        }

        if (!AppSettings.syncedLyrics.value) {
            serviceLyrics = null
            stopTicker()
            if (colorOs?.clear() == true) onColorOsLyricsChanged()
            return
        }

        val trackDurationMs = (player()?.duration ?: 0L).takeIf { it > 0 } ?: 0L

        // A track the player screen already has lyrics for, one played again
        // say, gets them on the lock screen without waiting for the lookup.
        val colorOsToken = colorOs?.select(currentSong)
        takePlayerLyrics(OriginOsMusicCard.playerLyrics.value)

        serviceLyricsJob?.cancel()
        serviceLyricsJob = scope.launch(Dispatchers.IO) {
            val localUri = currentSong.localUri
            var lines: List<LyricLine>? = null
            if (localUri != null) {
                lines = EmbeddedLyrics.forUri(context, localUri)
            }
            if (lines == null) {
                val found = LyricsRepository.lyrics(
                    videoId = currentSong.videoId,
                    title = currentSong.title,
                    artist = currentSong.artist,
                    durationMs = trackDurationMs,
                    album = currentSong.albumName,
                    sources = AppSettings.lyricsSources.value,
                    order = AppSettings.lyricsSourceOrder.value,
                    prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                )
                lines = found?.lines
            }
            withContext(Dispatchers.Main) {
                serviceLyrics = lines
                serviceLyricsFor = currentSong.videoId
                if (colorOs != null && colorOsToken != null && colorOsFromPlayer != colorOsToken &&
                    colorOs.accept(colorOsToken, lines?.let { ColorOsLyrics.lrcOf(it) })
                ) {
                    onColorOsLyricsChanged()
                }
                if (OriginOsMusicCard.isSupportedDevice() && lines != null) {
                    val lrc = OriginOsMusicCard.lrcOf(lines)
                    val mediaId = currentSong.videoId
                    if (lrc != null) {
                        val extras = OriginOsMusicCard.lyricsExtras(mediaId, lrc)
                        currentOriginOsExtras = extras
                        setSessionExtras(extras)
                    }
                }
                // Paused too: a track chosen while paused shows its own line
                // now, not only once Play is pressed.
                update()
            }
        }
    }

    fun startTicker() {
        if (OriginOsMusicCard.isSupportedDevice() && originLyricsTickerJob?.isActive != true) {
            originLyricsTickerJob = scope.launch(Dispatchers.Main) {
                while (isActive) {
                    val extras = currentOriginOsExtras
                    if (extras != null) {
                        setSessionExtras(extras)
                    }
                    delay(OriginOsMusicCard.LYRICS_RESEND_INTERVAL_MS)
                }
            }
        }
        if (lyricsTickerJob?.isActive == true) return
        lyricsTickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                update()
                delay(500L)
            }
        }
    }

    fun stopTicker() {
        originLyricsTickerJob?.cancel()
        originLyricsTickerJob = null
        lyricsTickerJob?.cancel()
        lyricsTickerJob = null
        update()
    }

    fun update() {
        val exoPlayer = player() ?: return
        val currentSong = exoPlayer.currentMediaItem?.toSong() ?: return
        // Between a track change and its own lookup, the last track's lines
        // would otherwise be timed against this one.
        val lines = serviceLyrics?.takeIf { serviceLyricsFor == currentSong.videoId }
        val pos = loopPositionMs() ?: exoPlayer.currentPosition
        // Not while a car is connected. Each line is a fresh now-playing update, every
        // couple of seconds, and Android Auto redraws Now Playing and its queue on each
        // one: a driver scrolling the queue was thrown back to the top. Lyrics streaming
        // on a car screen is the distraction its guidelines ask apps to avoid anyway.
        // The lock screen and notification read the same session, so they show the artist
        // too while a car is connected, and the lyric line again once it's gone.
        val subtitleText = lyricSubtitle(
            lines = lines.takeIf { AppSettings.syncedLyrics.value && !inCar() },
            positionMs = pos,
            artist = currentSong.artist,
        )

        val wanted = MediaMetadata.Builder()
            .setTitle(currentSong.playbackSource)
            .setSubtitle(subtitleText)
            .build()
        // Also when the deck holds something else: each ExoPlayer deck keeps its own playlist
        // metadata, so a crossfade, a version swap or an output rebuild hands the session a
        // stale queue title even when the subtitle (in a car, the artist) hasn't moved.
        if (subtitleText != lastPublishedSubtitle || exoPlayer.playlistMetadata != wanted) {
            lastPublishedSubtitle = subtitleText
            // The playlist metadata is only the trigger here: changing it makes the
            // session re-read SessionPlayer.getMediaMetadata, which carries the line.
            // It is also the queue's title in Android Auto, so it holds the queue's
            // source (Quick picks, the playlist's name), not the track: copying the
            // track's metadata in made the car's queue header read the song title.
            // No artwork at all: re-stating one on every tick once made media3 treat
            // the cover as changed that often and crash ("cannot use a recycled
            // source in createBitmap"); a field that is never set never changes.
            exoPlayer.playlistMetadata = wanted
        }
    }

    /**
     * What the lock screen of a ColorOS or OxygenOS phone reads out of the
     * session's metadata, under [ColorOsLyrics.KEY]: null on any other phone,
     * with lyrics or [AppSettings.colorOsLockScreenLyrics] switched off, and
     * with nothing playing.
     */
    fun colorOsLyricInfo(): String? {
        val colorOs = colorOs ?: return null
        if (!AppSettings.syncedLyrics.value || !AppSettings.colorOsLockScreenLyrics.value) return null
        val song = player()?.currentMediaItem?.toSong() ?: return null
        return colorOs.payload(song, context.packageName)
    }

    private fun takePlayerLyrics(shown: OriginOsMusicCard.PlayerLyrics?) {
        val colorOs = colorOs ?: return
        if (shown == null || !AppSettings.syncedLyrics.value) return
        val song = player()?.currentMediaItem?.toSong() ?: return
        if (shown.trackKey != OriginOsMusicCard.trackKeyOf(song)) return
        val token = colorOs.select(song) ?: return
        colorOsFromPlayer = token
        if (colorOs.accept(token, ColorOsLyrics.lrcOf(shown.lines))) onColorOsLyricsChanged()
    }

    /** The service is going. */
    fun release() {
        originLyricsTickerJob?.cancel()
        originLyricsTickerJob = null
        currentOriginOsExtras = null
        lyricsTickerJob?.cancel()
        lyricsTickerJob = null
        serviceLyricsJob?.cancel()
        serviceLyricsJob = null
        serviceLyrics = null
    }

    private companion object {
        /** How long the loop mix waits for a song's synced lyrics before planning on the vocal mask. */
        const val LOOP_MIX_LYRICS_TIMEOUT_MS = 10_000L
    }
}

/**
 * What the session's subtitle says at [positionMs]: the line being sung, marked
 * with a note, or [artist] before the first line, in an instrumental gap, and
 * when there are no synced [lines] at all.
 */
internal fun lyricSubtitle(lines: List<LyricLine>?, positionMs: Long, artist: String): String {
    if (lines.isNullOrEmpty()) return artist
    val line = lines.getOrNull(lines.indexOfLast { it.timeMs <= positionMs })
    return if (line != null && !line.isGap && line.text.isNotBlank()) "♪ ${line.text}" else artist
}

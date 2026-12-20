package com.music.bitchord.playback

import android.content.Context
import android.os.Bundle
import android.os.Process
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.music.bitchord.R
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.isUnresolvedSpotify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.withContext

/**
 * What an app the system doesn't vouch for may do: play, pause, skip and seek,
 * and read what is playing. Not replace or add to the queue, which would be
 * the library by another door.
 */
private val UNTRUSTED_PLAYER_COMMANDS: Player.Commands =
    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
        .removeAll(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)
        .build()

/**
 * The session's callback: who may connect, the app's own commands
 * ([perform]), and browsing and content resolution for Android Auto and
 * other MediaBrowser clients, which are [LibraryBrowser]'s.
 *
 * A car's request to play something lands in [onSetMediaItems]: a song row
 * plays the list it was browsed from as a bounded context ([bounded]), its
 * Shuffle row plays that list shuffled, the resume card and "play music"
 * carry on with the queue already loaded, and a request that can't be met
 * keeps the queue as it was and tells the driver why ([messages]).
 */
@androidx.media3.common.util.UnstableApi
internal class SessionCallback(
    private val context: Context,
    private val scope: CoroutineScope,
    private val library: LibraryBrowser,
    private val bounded: BoundedContextController,
    private val messages: CarMessages,
    private val player: () -> ExoPlayer?,
    /** Whether a Cast receiver or the watch is the speaker, which takes a plain queue. */
    private val casting: () -> Boolean,
    /** Carries out an app command; false for one the service doesn't know. */
    private val perform: (session: MediaSession, action: String, args: Bundle) -> Boolean,
) : MediaLibrarySession.Callback {

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        // The app's own commands and the library are only for controllers the
        // system vouches for. Any other app on the phone gets the transport and
        // what is playing, and nothing that browses, searches, likes or queues.
        if (!isTrusted(session, controller)) {
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailablePlayerCommands(UNTRUSTED_PLAYER_COMMANDS)
                .setAvailableSessionCommands(androidx.media3.session.SessionCommands.EMPTY)
                .build()
        }
        val sessionCommands = SessionCommands.available()
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
            .setAvailableSessionCommands(sessionCommands)
            .build()
    }

    /**
     * This app and its widget, the media notification, Android Auto and
     * Automotive, and what Media3 calls trusted: holders of
     * MEDIA_CONTENT_CONTROL (System UI, Bluetooth, the Google app) and apps
     * the user let read notifications (Wear's companion among them).
     */
    private fun isTrusted(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == Process.myUid() ||
            controller.isTrusted ||
            session.isMediaNotificationController(controller) ||
            session.isAutoCompanionController(controller) ||
            session.isAutomotiveController(controller)

    /**
     * A song tapped in the car's queue plays, as it does in every other car music app.
     * Android Auto only asks to move to the row (skip to queue item), so while paused
     * the driver saw the new song and still had to find Play.
     */
    override fun onPlayerInteractionFinished(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
        playerCommands: Player.Commands,
    ) {
        if (playerCommands.contains(Player.COMMAND_SEEK_TO_MEDIA_ITEM) &&
            (session.isAutoCompanionController(controllerInfo) || session.isAutomotiveController(controllerInfo)) &&
            !session.player.playWhenReady
        ) {
            session.player.play()
        }
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        if (!perform(session, customCommand.customAction, args)) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
        // The actual YouTube rating is asynchronous. The command itself has been accepted;
        // the notification is refreshed when the network write completes.
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    // The browse tree, its search and the item lookups are [library]'s;
    // see [LibraryBrowser].
    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> = library.onGetLibraryRoot(params)

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        library.onGetChildren(session, browser, parentId, page, pageSize, params)

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = library.onGetItem(mediaId)

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future(Dispatchers.Main) {
        resumption(isForPlayback)
    }

    /**
     * What a play button resumes: the queue the player holds, or with nothing
     * queued what the library can offer (see [LibraryBrowser.resumptionFallback]).
     */
    private suspend fun resumption(isForPlayback: Boolean): MediaSession.MediaItemsWithStartPosition {
        // Read on the main thread: the player refuses to be touched from any
        // other, and off it this threw before the fallback was ever reached.
        val fromQueue = withContext(Dispatchers.Main) {
            val activePlayer = player()
            if (activePlayer == null || activePlayer.mediaItemCount == 0) return@withContext null
            // A head unit gets the same bounded window used for queue
            // restoration, not a multi-megabyte Binder payload of thousands
            // of fully-described MediaItems.
            // (Ported from BitChord, github.com/kushagrasinghx/BitChord, GPL-3.0.)
            val count = activePlayer.mediaItemCount
            val currentIndex = activePlayer.currentMediaItemIndex.coerceIn(0, count - 1)
            val window = LastPlayed.window(count, currentIndex)
            MediaSession.MediaItemsWithStartPosition(
                ImmutableList.copyOf(window.map { activePlayer.getMediaItemAt(it) }),
                currentIndex - window.first,
                activePlayer.currentPosition.coerceAtLeast(0L),
            )
        }
        if (fromQueue != null) return fromQueue
        // That reads the disk, so it goes off the main thread.
        return withContext(Dispatchers.IO) { library.resumptionFallback(isForPlayback) }
    }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = library.onSearch(session, browser, query, params)

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        library.onGetSearchResult(query, page, pageSize, params)

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future(Dispatchers.IO) {
        try {
            setMediaItemsFor(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: PlayedInPlaceException) {
            // Not a failure: the queue is playing. Failing the request only stops
            // Media3 from replacing that queue with a copy of itself.
            throw e
        } catch (e: Exception) {
            // A failed request keeps the queue as it was; without this the car just did nothing.
            if (e is PartyLockedException) {
                messages.partyLocked()
                throw e
            }
            messages.error(
                context.getString(
                    when (e) {
                        is ExpiredBrowseContextException -> R.string.auto_unavailable_subtitle
                        is NothingToPlayException -> R.string.no_results
                        else -> R.string.auto_unavailable_title
                    },
                ),
            )
            throw e
        }
    }

    private suspend fun setMediaItemsFor(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): MediaSession.MediaItemsWithStartPosition {
        val selected = (if (startIndex in mediaItems.indices) mediaItems[startIndex] else null)
            ?: mediaItems.singleOrNull()
            ?: mediaItems.firstOrNull {
                it.mediaId.startsWith(LibraryBrowser.AUTO_BROWSE_PREFIX) || it.mediaId.startsWith(LibraryBrowser.AUTO_SHUFFLE_PREFIX)
            }
        // The resume card picks up the queue where it stopped, not that one track alone;
        // so does a voice "play music", which arrives as one item with no id and no query.
        if (selected?.mediaId == LibraryBrowser.MEDIA_RESUME_ID ||
            (
                mediaItems.size == 1 && selected?.mediaId.isNullOrEmpty() &&
                    selected?.requestMetadata?.searchQuery.isNullOrBlank() &&
                    selected?.requestMetadata?.mediaUri == null && selected?.localConfiguration == null
                )
        ) {
            // onCreate restores the saved queue, so there usually is one: just play it.
            // Handing Media3 a copy would reload the current track and cut the queue
            // down to its resumption window.
            val restarted = withContext(Dispatchers.Main) {
                val active = mediaSession.player
                if (active.mediaItemCount == 0) return@withContext null
                // "Play music" on an ended queue starts it again from the top. The player
                // keeps only a few songs behind the current one, so a context is rebuilt
                // from its registry record. The resume card instead replays the song it
                // shows, which is what Media3's play-button handling does on its own.
                if (active.playbackState == Player.STATE_ENDED && selected?.mediaId != LibraryBrowser.MEDIA_RESUME_ID) {
                    bounded.restartEnded()?.let { return@withContext it }
                    active.seekToDefaultPosition(0)
                }
                androidx.media3.common.util.Util.handlePlayButtonAction(active)
                throw PlayedInPlaceException()
            }
            if (restarted != null) return restarted
            return resumption(isForPlayback = true)
                .also { if (it.mediaItems.isEmpty()) throw NothingToPlayException() }
        }
        // A party guest whose host locked the controls can't replace the queue. Refused
        // here, before any path below prepares a context or clears the one the guest
        // returns to after the party; the wrapped player would only drop it silently.
        if (controller.packageName != context.packageName && ListenTogether.state.value.controlsLocked) {
            throw PartyLockedException()
        }
        val shuffleAll = selected?.mediaId?.startsWith(LibraryBrowser.AUTO_SHUFFLE_PREFIX) == true
        if (selected?.mediaId?.startsWith(LibraryBrowser.AUTO_BROWSE_PREFIX) == true || shuffleAll) {
            // An expired row throws here; onSetMediaItems reports it and the
            // failed future keeps the active queue.
            val (list, index) = try {
                if (shuffleAll) library.autoShuffleSelection(selected!!.mediaId) else library.autoBrowseSelection(selected!!.mediaId)
            } catch (expired: ExpiredBrowseContextException) {
                // A row from a list this run no longer holds: the Google app's "For you"
                // card keeps rows across restarts. Its list is loaded again, and the same
                // row played from that.
                val fresh = library.refreshedRow(mediaSession, controller, selected!!.mediaId) ?: throw expired
                return setMediaItemsFor(mediaSession, controller, listOf(fresh), 0, startPositionMs)
            }
            require(!list.page.songs[index].isUnresolvedSpotify) { "Selected track is unavailable" }
            val started = withContext(Dispatchers.Main) {
                if (list.cookie != null && list.cookie != Innertube.identity) throw ExpiredBrowseContextException()
                // As the phone's playlist Shuffle button: shuffle on, for the queue about to start.
                if (shuffleAll) QueueShuffle.enableForNextQueue()
                if (casting()) return@withContext null
                val token = BoundedContextRequests.put(
                    BoundedContextRequests.Request(
                        songs = list.page.songs,
                        startIndex = index,
                        source = list.source,
                        continuationToken = list.page.continuation,
                        shuffle = QueueShuffle.enabled.value,
                    ),
                )
                val request = checkNotNull(BoundedContextRequests.take(token))
                val result = bounded.prepare(request)
                if (result == null) {
                    BoundedContextRequests.discard(token)
                    error("Player unavailable or browse context contains no playable tracks")
                }
                MediaSession.MediaItemsWithStartPosition(
                    result.mediaItems, result.startIndex, startPositionMs.coerceAtLeast(0L),
                )
            }
            if (started != null) return started
            // Cast uses an explicit queue. Resolve browser-only ids to real tracks.
            val songs = list.page.songs
            val castIndex = if (shuffleAll) 0 else (0 until index).count { !songs[it].isUnresolvedSpotify }
            val items = songs.filterNot { it.isUnresolvedSpotify }.map { it.toMediaItem() }
                .let { if (shuffleAll) it.shuffled() else it }
            withContext(Dispatchers.Main) { bounded.clearBoundedContext() }
            return MediaSession.MediaItemsWithStartPosition(
                ImmutableList.copyOf(items), castIndex, startPositionMs.coerceAtLeast(0L),
            )
        }
        val resolved = library.resolveMediaItems(mediaItems)
        // Nothing playable (offline voice, an empty search): fail and keep the queue,
        // rather than hand the player items with no stream.
        if (resolved.isEmpty()) throw NothingToPlayException()
        // A new plain queue replaces whatever album was playing, as the phone's own
        // playSongs does; left registered, that album topped itself up behind it.
        // Not for the app itself: playSongs has cleared it already and set up the
        // canonical order a second clear would wipe.
        // (This app's own controller has already set up what it asks for.)
        if (controller.packageName != context.packageName) {
            withContext(Dispatchers.Main) { bounded.clearBoundedContext() }
        }
        val validIndex = startIndex.coerceIn(0, (resolved.size - 1).coerceAtLeast(0))
        return MediaSession.MediaItemsWithStartPosition(
            ImmutableList.copyOf(resolved),
            validIndex,
            startPositionMs.coerceAtLeast(0L),
        )
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> = scope.future(Dispatchers.IO) {
        library.resolveMediaItems(mediaItems).also {
            if (it.isEmpty() && mediaItems.isNotEmpty()) {
                val first = mediaItems.first()
                messages.error(
                    context.getString(
                        when {
                            !first.requestMetadata.searchQuery.isNullOrBlank() -> R.string.no_results
                            first.mediaId.startsWith("playlist:") || first.mediaId.startsWith("browse:") ->
                                R.string.auto_empty_playlists_subtitle
                            else -> R.string.auto_unavailable_subtitle
                        },
                    ),
                )
            }
        }
    }
}

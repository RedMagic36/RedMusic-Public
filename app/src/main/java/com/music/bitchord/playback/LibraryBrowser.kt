package com.music.bitchord.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.music.bitchord.R
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeFeed
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.isUnresolvedSpotify
import com.music.bitchord.download.Downloads
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The media library Android Auto and every other media browser sees: four
 * root tabs (Quick picks, Recents, Liked songs and Library, which holds the
 * playlists, Explore's moods and genres, the downloads, the device's own
 * music and, during a party, Listen together), a playlist, album or artist's
 * songs, item lookups, search, and what a browser's request to play
 * something resolves to.
 *
 * A song row points into the list it was browsed from ([autoBrowseItems]),
 * so tapping it plays that whole list from there, as the phone does. The
 * feeds behind the tabs are cached briefly, per account, and revalidated in
 * the background (see [refreshFolderInBackground]): Auto re-asks for a folder
 * every time it is opened, including just backing out and back in. A fetch
 * that fails says so, rather than showing an empty list.
 *
 * Covers reach the car through [CarArtwork], the first screenful inline.
 *
 * [SessionCallback] hands every browse call here; what a session does with
 * the player (custom commands, resuming the queue it holds) stays there.
 *
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */
@UnstableApi
internal class LibraryBrowser(
    private val context: Context,
    private val scope: CoroutineScope,
    private val messages: CarMessages,
) {
    private val searchRanked = ConcurrentHashMap<String, List<SearchResult>>()
    private val searchEmptyAt = ConcurrentHashMap<String, Long>()
    private val songCache = ConcurrentHashMap<String, Song>()

    /**
     * [YtMusicRepository.history] cached for Android Auto's browse tree.
     */
    private var cachedRecents: Pair<Long, List<Song>>? = null
    private var cachedRecentsCookie: String? = null
    private val recentsMutex = Mutex()
    private val RECENTS_CACHE_TTL_MS = 30_000L

    /** Null when the fetch failed or timed out, which the car must not show as "no songs". */
    private suspend fun cachedRecentsSongs(): List<Song>? = recentsMutex.withLock {
        val cookie = Innertube.identity
        cachedRecents?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < RECENTS_CACHE_TTL_MS && songs.isNotEmpty() &&
                cachedRecentsCookie == cookie
            ) return songs
        }
        val songs = try {
            withTimeoutOrNull(4000L) {
                // history(), not recents(): recents() turns a failed fetch into an
                // empty success, which read as "nothing played" on weak car data.
                // The tab is signed-in only, which is all recents() adds.
                YtMusicRepository.history().getOrNull()
            }
        } catch (_: Exception) {
            null
        }
        // Fetched for an account that's no longer signed in: neither kept nor shown.
        if (cookie != Innertube.identity) return null
        if (!songs.isNullOrEmpty()) {
            cachedRecents = SystemClock.elapsedRealtime() to songs
            cachedRecentsCookie = cookie
            songs.forEach { songCache[it.videoId] = it }
        }
        songs
    }

    /**
     * [YtMusicRepository.quickPicks] cached for Android Auto's browse tree.
     * Excludes listening history songs to guarantee strictly unique data.
     */
    private var cachedQuickPicks: Pair<Long, List<Song>>? = null
    private var cachedQuickPicksCookie: String? = null
    private val quickPicksMutex = Mutex()
    private val QUICK_PICKS_CACHE_TTL_MS = 60_000L
    @Volatile private var quickPicksFailedAt = Long.MIN_VALUE / 2

    /** Null when the fetch failed or timed out, as with [cachedRecentsSongs]. */
    private suspend fun cachedQuickPicksSongs(): List<Song>? = quickPicksMutex.withLock {
        val cookie = Innertube.identity
        cachedQuickPicks?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < QUICK_PICKS_CACHE_TTL_MS && songs.isNotEmpty() &&
                cachedQuickPicksCookie == cookie
            ) return songs
        }
        // The root's prewarm and the tab's own open would otherwise each wait out
        // a full timeout on a dead connection before the downloads fallback shows.
        if (SystemClock.elapsedRealtime() - quickPicksFailedAt < FAILURE_MEMO_MS) return null
        val recentsIds = snapshotRecents().mapTo(HashSet()) { it.videoId }
        val songs = try {
            withTimeoutOrNull(4000L) {
                // The FEmusic_home page the root's prewarm has just fetched, rather than a second
                // copy; without one, quickPicks fetches it. Inside the timeout, so a dead
                // connection still falls back to downloads after 4 s, not 4 s plus home's 2.5.
                val home = cachedHomeFeed()?.shelves
                YtMusicRepository.quickPicks(excludeSongIds = recentsIds, shelves = home).getOrNull()
            }
        } catch (_: Exception) {
            null
        }?.takeUnless {
            // quickPicks() hides a failed home fetch as an empty success, and a real
            // home feed is never empty: so empty is a failure, whatever the network says.
            it.isEmpty()
        }
        if (songs == null) quickPicksFailedAt = SystemClock.elapsedRealtime()
        if (cookie != Innertube.identity) return null
        if (!songs.isNullOrEmpty()) {
            cachedQuickPicks = SystemClock.elapsedRealtime() to songs
            cachedQuickPicksCookie = cookie
            songs.forEach { songCache[it.videoId] = it }
        }
        songs
    }

    /**
     * [YtMusicRepository.browseSongs] for Liked Music cached for Android Auto's browse tree.
     */
    private var cachedLiked: Pair<Long, List<Song>>? = null
    private var cachedLikedCookie: String? = null
    private var cachedLikedPage: YtMusicRepository.SongPage? = null
    private val likedMutex = Mutex()
    private val LIKED_CACHE_TTL_MS = 60_000L

    private suspend fun cachedLikedSongs(): List<Song>? = likedMutex.withLock {
        val cookie = Innertube.identity
        if (cookie == null) {
            cachedLiked = null
            cachedLikedPage = null
            cachedLikedCookie = null
            return null
        }
        if (cachedLikedCookie != null && cachedLikedCookie != cookie) {
            cachedLikedPage = null
            cachedLiked = null
        }
        cachedLiked?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < LIKED_CACHE_TTL_MS && songs.isNotEmpty()) return songs
        }
        val page = try {
            withTimeoutOrNull(4000L) {
                val liked = YtMusicRepository.browseSongs(YtMusicRepository.LIKED_MUSIC)
                liked.getOrNull()?.takeIf { it.songs.isNotEmpty() }
                    ?: YtMusicRepository.browseSongs("LM").getOrNull()?.takeIf { it.songs.isNotEmpty() }
                    ?: run {
                        val libPlaylists = YtMusicRepository.libraryPlaylists().getOrNull()
                        val likedCard = libPlaylists?.firstOrNull {
                            it.browseId == "VLLM" || it.title.contains("liked", ignoreCase = true)
                        }
                        val likedBrowseId = likedCard?.browseId
                        if (likedBrowseId != null) {
                            YtMusicRepository.browseSongs(likedBrowseId).getOrNull()?.takeIf { it.songs.isNotEmpty() }
                        } else null
                    }
                    ?: YtMusicRepository.browseSongs("FEmusic_liked_videos").getOrNull()?.takeIf { it.songs.isNotEmpty() }
                    // Every route came back empty. If the main one failed outright that is
                    // "couldn't load" (null), not "no liked songs".
                    ?: if (liked.isFailure) null else YtMusicRepository.SongPage(emptyList(), null)
            }
        } catch (_: Exception) {
            null
        }
        // Fetched for an account that's no longer signed in: neither cached, seeded nor shown.
        if (cookie != Innertube.identity) return null
        val songs = page?.songs ?: return null
        if (songs.isNotEmpty()) {
            cachedLikedPage = page
            cachedLiked = SystemClock.elapsedRealtime() to songs
            cachedLikedCookie = cookie
            songs.forEach { songCache[it.videoId] = it }
            LikeState.seedLiked(songs.mapTo(HashSet()) { it.videoId })
        }
        songs
    }

    /**
     * [YtMusicRepository.home] cached briefly for Android Auto's browse tree.
     *
     * Quick picks and the fallbacks behind it read the same home feed, and
     * Auto re-runs `onGetChildren` every time a folder is opened, including
     * just backing out and back in. The window is short enough that a
     * pull-to-refresh-style wait for genuinely new content never has to wait
     * this long for it.
     */
    private var cachedHome: Pair<Long, HomeFeed>? = null
    private var cachedHomeCookie: String? = null
    private val homeMutex = Mutex()
    private val HOME_CACHE_TTL_MS = 60_000L
    private val HOME_NETWORK_TIMEOUT_MS = 2_500L

    private suspend fun cachedHomeFeed(): HomeFeed? = homeMutex.withLock {
        val cookie = Innertube.identity
        cachedHome?.let { (at, feed) ->
            if (SystemClock.elapsedRealtime() - at < HOME_CACHE_TTL_MS && cachedHomeCookie == cookie) return feed
        }
        val feed = try {
            withTimeoutOrNull(HOME_NETWORK_TIMEOUT_MS) {
                YtMusicRepository.home().getOrNull()
            }
        } catch (_: Exception) {
            null
        } ?: return null
        if (cookie != Innertube.identity) return null
        cachedHome = SystemClock.elapsedRealtime() to feed
        cachedHomeCookie = cookie
        feed
    }

    private var cachedPlaylistCards: Pair<Long, List<ShelfItem>>? = null
    private var cachedPlaylistCookie: String? = null
    private val playlistsMutex = Mutex()
    private val PLAYLISTS_CACHE_TTL_MS = 60_000L

    /** Null when the fetch failed or timed out, as with [cachedRecentsSongs]. */
    private suspend fun fetchPlaylistCards(): List<ShelfItem>? = try {
        withTimeoutOrNull(3_000L) {
            YtMusicRepository.libraryPlaylists().getOrNull()
                ?: YtMusicRepository.userPlaylists().getOrNull()?.map {
                    ShelfItem(
                        title = it.title,
                        subtitle = it.subtitle,
                        thumbnailUrl = it.thumbnailUrl,
                        videoId = null,
                        browseId = "VL${it.playlistId}",
                    )
                }
        }
    } catch (_: Exception) {
        null
    }

    private suspend fun cachedPlaylistCards(): List<ShelfItem>? = playlistsMutex.withLock {
        val cookie = Innertube.identity
        if (cookie == null) {
            cachedPlaylistCards = null
            cachedPlaylistCookie = null
            return null
        }
        if (cachedPlaylistCookie != null && cachedPlaylistCookie != cookie) {
            cachedPlaylistCards = null
        }
        cachedPlaylistCards?.let { (at, cards) ->
            if (SystemClock.elapsedRealtime() - at < PLAYLISTS_CACHE_TTL_MS && cards.isNotEmpty()) return cards
        }
        val cards = fetchPlaylistCards()
        if (cookie != Innertube.identity) return null
        if (!cards.isNullOrEmpty()) {
            cachedPlaylistCards = SystemClock.elapsedRealtime() to cards
            cachedPlaylistCookie = cookie
        }
        cards
    }

    // After an account switch the old account's lists are not shown, even briefly.
    private fun snapshotRecents(): List<Song> =
        ofAccount(cachedRecents?.second, cachedRecentsCookie, Innertube.identity).orEmpty()
    private fun snapshotQuickPicks(): List<Song> =
        ofAccount(cachedQuickPicks?.second, cachedQuickPicksCookie, Innertube.identity).orEmpty()
    // Signed out has no Liked songs or playlists of its own.
    private fun snapshotLiked(): List<Song> =
        Innertube.identity?.let { ofAccount(cachedLiked?.second, cachedLikedCookie, it) }.orEmpty()
    private fun snapshotPlaylistCards(): List<ShelfItem> =
        Innertube.identity?.let { ofAccount(cachedPlaylistCards?.second, cachedPlaylistCookie, it) }.orEmpty()
    // Any age is fine for an offline fallback; another account's feed is not.
    private fun snapshotHome(): HomeFeed? =
        ofAccount(cachedHome?.second, cachedHomeCookie, Innertube.identity)

    private fun isFresh(at: Long, ttlMs: Long): Boolean =
        SystemClock.elapsedRealtime() - at < ttlMs

    private fun isRecentsFresh(): Boolean =
        cachedRecents?.let { (at, songs) -> songs.isNotEmpty() && isFresh(at, RECENTS_CACHE_TTL_MS) } ?: false

    private fun isQuickPicksFresh(): Boolean =
        cachedQuickPicks?.let { (at, songs) -> songs.isNotEmpty() && isFresh(at, QUICK_PICKS_CACHE_TTL_MS) } ?: false

    private fun isLikedFresh(): Boolean =
        snapshotLiked().isNotEmpty() && cachedLiked?.let { (at, _) -> isFresh(at, LIKED_CACHE_TTL_MS) } == true

    private fun isPlaylistsFresh(): Boolean =
        snapshotPlaylistCards().isNotEmpty() && cachedPlaylistCards?.let { (at, _) -> isFresh(at, PLAYLISTS_CACHE_TTL_MS) } == true

    private fun refreshFolderInBackground(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        params: LibraryParams?,
        fetch: suspend () -> Int,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val freshCount = fetch()
                if (freshCount > 0) {
                    withContext(Dispatchers.Main) { session.notifyChildrenChanged(browser, parentId, freshCount, params) }
                }
            } catch (_: Exception) {
                // The existing snapshot remains usable when revalidation fails.
            }
        }
    }

    /** A browsed list: the songs, the account they were listed for, and what the queue calls it. */
    internal data class AutoBrowseContext(
        val page: YtMusicRepository.SongPage,
        val cookie: String?,
        val source: QueueSource,
    )

    // Each browse response retains its own order, even if another client browses later.
    private val autoBrowseContexts = LinkedHashMap<String, AutoBrowseContext>()

    /**
     * [songs] as car rows that each point into this list, so a tapped song plays
     * the list on from there rather than alone; with [withShuffle], led by a
     * Shuffle row that plays all of it in random order.
     */
    private fun autoBrowseItems(
        songs: List<Song>,
        source: QueueSource,
        continuation: String? = null,
        cookie: String? = Innertube.identity,
        withShuffle: Boolean = false,
    ): List<MediaItem> {
        if (songs.isEmpty()) return emptyList()
        val browsed = AutoBrowseContext(YtMusicRepository.SongPage(songs, continuation), cookie, source)
        val token = synchronized(autoBrowseContexts) {
            val existing = autoBrowseContexts.entries.firstOrNull { it.value == browsed }
            if (existing != null) {
                // Re-insert to refresh MRU order in LinkedHashMap
                autoBrowseContexts.remove(existing.key)
                autoBrowseContexts[existing.key] = browsed
                existing.key
            } else {
                UUID.randomUUID().toString().also { key ->
                    if (autoBrowseContexts.size >= MAX_AUTO_BROWSE_CONTEXTS) autoBrowseContexts.remove(autoBrowseContexts.keys.first())
                    autoBrowseContexts[key] = browsed
                }
            }
        }
        val rows = songs.mapIndexed { index, song ->
            song.toMediaItem().buildUpon()
                .setMediaId(autoBrowseRowId(token, index, song.videoId, source.id))
                .build()
        }
        return if (withShuffle && songs.count { !it.isUnresolvedSpotify } >= 2) listOf(shuffleRow(autoShuffleId(token, source.id))) + rows else rows
    }

    /** Explore's categories, per account; YouTube changes them rarely, so they last the session. */
    @Volatile private var cachedExplore: Pair<String?, List<MoodGenreSection>>? = null

    /** Null when the fetch failed or timed out, as with the other car lists. */
    private suspend fun cachedExploreSections(): List<MoodGenreSection>? {
        val identity = Innertube.identity
        cachedExplore?.takeIf { it.first == identity }?.let { return it.second }
        val sections = withTimeoutOrNull(4000L) { YtMusicRepository.moodAndGenres().getOrNull() } ?: return null
        if (identity == Innertube.identity && sections.isNotEmpty()) cachedExplore = identity to sections
        return sections
    }

    /**
     * "Shuffle" at the head of a song list: the whole list in random order, as the
     * Shuffle button on the phone's playlist page plays it. Android Auto draws no buttons on
     * a list (its browse actions are Automotive-only), so it's the first entry, with a red
     * tile where a song has its cover, so it reads as an action rather than a track.
     */
    private fun shuffleRow(mediaId: String): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(context.getString(R.string.shuffle))
                .setArtworkUri(Uri.parse("android.resource://${context.packageName}/${R.drawable.ic_auto_shuffle_tile}"))
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(
                    Bundle().apply {
                        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, CONTENT_STYLE_LIST_ITEM_HINT_VALUE)
                    },
                )
                .build(),
        )
        .build()

    fun onGetLibraryRoot(
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val isRecent = params?.isRecent == true ||
            params?.extras?.getBoolean("android.service.media.extra.RECENT") == true ||
            params?.extras?.getBoolean("androidx.media.MediaBrowserCompat.EXTRA_RECENT") == true

        val rootId = if (isRecent) MEDIA_RESUME_ID else MEDIA_ROOT_ID
        // The car's size hint only ever raises the cover size. Android Auto sends its own
        // key (BrowserIconSize, 196 on a head unit), which undershoots the tiles it draws
        // on a dense screen, so covers never go below the player's own size.
        (params?.extras?.getInt(MEDIA_ART_SIZE_HINT, 0)?.takeIf { it > 0 }
            ?: params?.extras?.getInt(AUTO_BROWSER_ICON_SIZE, 0)?.takeIf { it > 0 })?.let {
            CarArtwork.sizePx = it.coerceIn(NOTIFICATION_ART_PX, CarArtwork.MAX_SIZE_PX)
        }
        val rootExtras = buildContentStyleBundle(
            CONTENT_STYLE_GRID_ITEM_HINT_VALUE,
            CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
        )
        val rootItem = MediaItem.Builder()
            .setMediaId(rootId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(context.getString(R.string.app_name))
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setExtras(rootExtras)
                    .build(),
            )
            .build()
        val rootParams = LibraryParams.Builder()
            .setExtras(rootExtras)
            .setRecent(isRecent)
            .build()
        // System UI asks for the recent root at boot; it needs nothing from the network.
        if (!isRecent) scope.launch(Dispatchers.IO) {
            try {
                cachedHomeFeed()
                // Quick picks is the tab the car opens first, and it has its own fetch.
                cachedQuickPicksSongs()
            } catch (_: Exception) {}
        }

        return Futures.immediateFuture(LibraryResult.ofItem(rootItem, rootParams))
    }

    fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.IO) {
        val isGridFolder = parentId == MEDIA_ROOT_ID || parentId == MEDIA_PLAYLISTS_ID || parentId == MEDIA_PARTY_ID ||
            parseMoodMediaId(parentId) != null
        val items: List<MediaItem> = when (parentId) {
            // Four, because Android Auto draws the root as tabs and drops
            // every child past KEY_ROOT_CHILDREN_LIMIT (4): a fifth tab took
            // Downloads, the one folder that plays with no signal, with it.
            MEDIA_ROOT_ID -> listOf(
                createFolderItem(MEDIA_QUICK_PICKS_ID, context.getString(R.string.shelf_quick_picks), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                createFolderItem(MEDIA_RECENTS_ID, context.getString(R.string.shelf_recents), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                createFolderItem(MEDIA_LIKED_ID, context.getString(R.string.auto_liked), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                createFolderItem(MEDIA_MORE_ID, context.getString(R.string.library), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
            )
            MEDIA_MORE_ID -> listOfNotNull(
                // Only while a party is on, and first: its QR to scan and who's listening.
                partyFolderItem(),
                createFolderItem(MEDIA_PLAYLISTS_ID, context.getString(R.string.playlists), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, isGrid = true),
                // YouTube's moods & genres, under the phone's name for them.
                createFolderItem(MEDIA_EXPLORE_ID, context.getString(R.string.explore), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                createFolderItem(MEDIA_DOWNLOADS_ID, context.getString(R.string.downloads), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                createFolderItem(MEDIA_LOCAL_MUSIC_ID, context.getString(R.string.local_music), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
            )
            MEDIA_PARTY_ID -> partyItems()
            MEDIA_PARTY_LISTENERS_ID -> if (ListenTogether.state.value.inParty) partyListeners()
                else listOf(createInfoItem("msg:party_ended", context.getString(R.string.auto_party_ended)))
            // Categories as rows under YouTube's own headings; a cover each would cost a request each.
            MEDIA_EXPLORE_ID -> {
                val sections = cachedExploreSections()
                when {
                    sections == null -> listOf(loadFailedItem(parentId))
                    sections.none { it.items.isNotEmpty() } -> listOf(createInfoItem("msg:empty_explore", context.getString(R.string.nothing_to_explore)))
                    else -> sections.flatMap { section ->
                        section.items.map { mood ->
                            createFolderItem(moodMediaId(mood.browseId, mood.params), mood.title, mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, isGrid = true)
                                .inGroup(section.title)
                        }
                    }
                }
            }
            // System UI's resume card: one playable item, what was last playing.
            // Empty when nothing has played, which is how it knows to show no card.
            MEDIA_RESUME_ID -> listOfNotNull(resumeItem())
            // Recent is the account's listening history: nothing to show signed out.
            MEDIA_RECENTS_ID -> if (Innertube.identity == null) {
                listOf(createLoginPromptItem()).also { messages.promptSignIn() }
            } else {
                val snapshot = snapshotRecents()
                val songs = if (snapshot.isNotEmpty()) {
                    if (!isRecentsFresh()) {
                        refreshFolderInBackground(session, browser, parentId, params) {
                            cachedRecentsSongs()?.size ?: 0
                        }
                    }
                    snapshot
                } else {
                    val asked = Innertube.identity
                    cachedRecentsSongs() ?: if (asked != Innertube.identity && Innertube.identity != null) cachedRecentsSongs() else null
                }
                songs?.forEach { songCache[it.videoId] = it }
                if (songs == null && Innertube.identity == null) {
                    listOf(createLoginPromptItem()).also { messages.promptSignIn() }
                } else if (songs == null) {
                    listOf(loadFailedItem(parentId))
                } else if (songs.isNotEmpty()) {
                    autoBrowseItems(songs, QueueSource(context.getString(R.string.shelf_recents), PlaybackSourceType.BROWSE, parentId))
                } else {
                    listOf(
                        createInfoItem(
                            "msg:empty_recents",
                            context.getString(R.string.auto_empty_recents_title),
                            context.getString(R.string.auto_empty_recents_subtitle),
                        ),
                    )
                }
            }
            MEDIA_QUICK_PICKS_ID -> {
                val snapshot = snapshotQuickPicks()
                val songs = if (snapshot.isNotEmpty()) {
                    if (!isQuickPicksFresh()) {
                        refreshFolderInBackground(session, browser, parentId, params) {
                            cachedQuickPicksSongs()?.size ?: 0
                        }
                    }
                    snapshot
                } else {
                    val asked = Innertube.identity
                    val fetched = cachedQuickPicksSongs() ?: if (asked != Innertube.identity) cachedQuickPicksSongs() else null
                    if (fetched == null) {
                        // Showing a fallback: try once more after the failure memo, and
                        // put real picks in place if the signal has come back.
                        refreshFolderInBackground(session, browser, parentId, params) {
                            delay(FAILURE_MEMO_MS)
                            cachedQuickPicksSongs()?.size ?: 0
                        }
                    }
                    fetched.orEmpty().ifEmpty {
                        snapshotHome()?.shelves?.flatMap { it.items }
                            ?.mapNotNull { it.toSongOrNull() }
                            ?.distinctBy { it.videoId }
                            .orEmpty()
                    }.ifEmpty {
                        // No signal on a cold start: the first tab still plays, from downloads.
                        // Unshuffled, so reopening the tab reuses one browse context.
                        Downloads.getDownloadedSongs(context).take(MAX_AUTO_PAGE_SIZE)
                    }
                }
                songs.forEach { songCache[it.videoId] = it }
                // A real home feed is never empty, so nothing here means nothing loaded
                // and nothing is downloaded either.
                if (songs.isNotEmpty()) {
                    autoBrowseItems(songs, QueueSource(context.getString(R.string.shelf_quick_picks), PlaybackSourceType.BROWSE, parentId))
                } else {
                    listOf(loadFailedItem(parentId))
                }
            }
            MEDIA_LIKED_ID -> {
                if (Innertube.identity == null) {
                    listOf(createLoginPromptItem()).also { messages.promptSignIn() }
                } else {
                    val snapshot = snapshotLiked()
                    // Read before a refresh starts: it holds likedMutex for its whole
                    // network fetch, so waiting on the lock here stalled the tab.
                    var likedPage = cachedLikedPage
                    var pageCookie = cachedLikedCookie
                    val songs = if (snapshot.isNotEmpty()) {
                        if (!isLikedFresh()) {
                            refreshFolderInBackground(session, browser, parentId, params) {
                                cachedLikedSongs()?.size ?: 0
                            }
                        }
                        snapshot
                    } else {
                        val asked = Innertube.identity
                        (cachedLikedSongs() ?: if (asked != Innertube.identity && Innertube.identity != null) cachedLikedSongs() else null).also {
                            likedPage = cachedLikedPage
                            pageCookie = cachedLikedCookie
                        }
                    }
                    songs?.forEach { songCache[it.videoId] = it }
                    if (songs == null && Innertube.identity == null) {
                        listOf(createLoginPromptItem()).also { messages.promptSignIn() }
                    } else if (songs == null) {
                        listOf(loadFailedItem(parentId))
                    } else if (songs.isNotEmpty()) {
                        if (pageCookie != Innertube.identity) {
                            listOf(unavailableItem(parentId))
                        } else {
                            autoBrowseItems(
                                likedPage?.songs ?: songs,
                                QueueSource(context.getString(R.string.auto_liked), PlaybackSourceType.BROWSE, YtMusicRepository.LIKED_MUSIC),
                                likedPage?.continuation,
                                pageCookie,
                                withShuffle = true,
                            )
                        }
                    } else {
                        listOf(
                            createInfoItem(
                                "msg:empty_liked",
                                context.getString(R.string.auto_empty_liked_title),
                                context.getString(R.string.auto_empty_liked_subtitle),
                            ),
                        )
                    }
                }
            }
            MEDIA_DOWNLOADS_ID -> {
                val downloaded = Downloads.getDownloadedSongs(context)
                downloaded.forEach { songCache[it.videoId] = it }
                if (downloaded.isNotEmpty()) {
                    autoBrowseItems(downloaded, QueueSource(context.getString(R.string.downloads), PlaybackSourceType.BROWSE, parentId), cookie = null, withShuffle = true)
                } else {
                    listOf(
                        createInfoItem(
                            "msg:empty_downloads",
                            context.getString(R.string.auto_empty_offline_title),
                            context.getString(R.string.auto_empty_offline_subtitle),
                        ),
                    )
                }
            }
            MEDIA_PLAYLISTS_ID -> {
                if (Innertube.identity == null) {
                    listOf(createLoginPromptItem()).also { messages.promptSignIn() }
                } else {
                    val snapshot = snapshotPlaylistCards()
                    val playlists = if (snapshot.isNotEmpty()) {
                        if (!isPlaylistsFresh()) {
                            refreshFolderInBackground(session, browser, parentId, params) {
                                cachedPlaylistCards()?.size ?: 0
                            }
                        }
                        snapshot
                    } else {
                        val asked = Innertube.identity
                        cachedPlaylistCards() ?: if (asked != Innertube.identity && Innertube.identity != null) cachedPlaylistCards() else null
                    }
                    if (playlists == null && Innertube.identity == null) {
                        listOf(createLoginPromptItem()).also { messages.promptSignIn() }
                    } else if (playlists == null) {
                        listOf(loadFailedItem(parentId))
                    } else if (playlists.any { !it.isLikedMusic() }) {
                        // Liked Music is the Liked songs tab already, under that name.
                        playlists.filterNot { it.isLikedMusic() }.map(::shelfToGridPlaylistItem)
                    } else {
                        // Loaded, and there are none: no "check your connection" here.
                        listOf(createInfoItem("msg:empty_playlists", context.getString(R.string.auto_empty_playlists_title)))
                    }
                }
            }
            MEDIA_LOCAL_MUSIC_ID -> {
                val local = LocalMediaRepository.getLocalMusic(context)
                local.forEach { songCache[it.videoId] = it }
                if (local.isNotEmpty()) {
                    autoBrowseItems(local, QueueSource(context.getString(R.string.local_music), PlaybackSourceType.BROWSE, parentId), cookie = null, withShuffle = true)
                } else if (!LocalMediaRepository.hasStoragePermission(context)) {
                    // Without the permission the scan sees nothing, which isn't "no files".
                    listOf(
                        createInfoItem(
                            "msg:local_permission",
                            context.getString(R.string.auto_local_permission_title),
                            context.getString(R.string.auto_local_permission_subtitle),
                        ),
                    )
                } else {
                    listOf(
                        createInfoItem(
                            "msg:empty_local",
                            // Device files, not downloads: "download songs" was the wrong advice here.
                            context.getString(R.string.no_local_audio_found),
                        ),
                    )
                }
            }
            else -> {
                when {
                    // A mood or genre: its playlists as covers, one heading per YouTube shelf.
                    parseMoodMediaId(parentId) != null -> {
                        val (browseId, moodParams) = parseMoodMediaId(parentId)!!
                        val shelves = withTimeoutOrNull(4000L) { YtMusicRepository.moodGenreShelves(browseId, moodParams).getOrNull() }
                        val rows = shelves?.flatMap { shelf ->
                            // "Playlist • YouTube Music" on every tile only gets cut off; the title is enough.
                            shelf.items.filter { it.browseId != null }.map { shelfToGridPlaylistItem(it.copy(subtitle = "")).inGroup(shelf.title) }
                        }
                        when {
                            rows == null -> listOf(loadFailedItem(parentId))
                            rows.isEmpty() -> listOf(createInfoItem("msg:empty|$parentId", context.getString(R.string.nothing_to_explore)))
                            else -> rows
                        }
                    }
                    parentId.startsWith("playlist:") || parentId.startsWith("browse:") -> {
                        val id = parentId.substringAfter(':')
                        val browseId = if (parentId.startsWith("playlist:")) "VL$id" else id
                        val cookie = Innertube.identity
                        val (songPage, artistName) = browsePage(id, browseId)
                        val rows = songPage?.let {
                            it.songs.forEach { song -> songCache[song.videoId] = song }
                            val source = QueueSource(
                                artistName ?: it.header?.title ?: context.getString(R.string.playlists),
                                PlaybackSourceType.BROWSE,
                                browseId,
                            )
                            autoBrowseItems(it.songs, source, it.continuation, cookie, withShuffle = true).let { rows ->
                                if (artistName == null) rows else rows.map { row ->
                                    // The Shuffle row leads, so a song row's index comes from its id.
                                    val index = parseAutoBrowseRowId(row.mediaId)?.index
                                    index?.let { i -> row.onArtistPage(it.songs[i], artistName) } ?: row
                                }
                            }
                        }
                        // A blank list reads as broken; say what happened instead.
                        when {
                            rows == null -> listOf(loadFailedItem(parentId))
                            rows.isEmpty() -> listOf(
                                createInfoItem(
                                    "msg:empty|$parentId",
                                    context.getString(if (parentId.startsWith("playlist:")) R.string.spotify_empty_tracks else R.string.no_results),
                                ),
                            )
                            else -> rows
                        }
                    }
                    else -> {
                        val cachedSong = songCache[parentId]
                        if (cachedSong != null) {
                            listOf(cachedSong.toMediaItem())
                        } else {
                            listOf(unavailableItem(parentId))
                        }
                    }
                }
            }
        }
        val returnParams = LibraryParams.Builder().setExtras(
            buildContentStyleBundle(
                if (isGridFolder) CONTENT_STYLE_GRID_ITEM_HINT_VALUE else CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
                playableStyleFor(parentId),
            ),
        ).build()
        LibraryResult.ofItemList(ImmutableList.copyOf(paginate(items, page, pageSize).withInlineCovers().map { it.forCar() }), returnParams)
    }

    fun onGetItem(
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future(Dispatchers.IO) {
        if (mediaId.startsWith(AUTO_SHUFFLE_PREFIX)) {
            return@future LibraryResult.ofItem(shuffleRow(mediaId), null)
        }
        if (mediaId.startsWith(AUTO_BROWSE_PREFIX)) {
            val selection = runCatching { autoBrowseSelection(mediaId) }.getOrNull()
            if (selection != null) {
                val (list, index) = selection
                return@future LibraryResult.ofItem(
                    list.page.songs[index].toMediaItem().buildUpon().setMediaId(mediaId).build().forCar(), null,
                )
            }
        }
        val item = when (mediaId) {
            MEDIA_ROOT_ID -> MediaItem.Builder()
                .setMediaId(MEDIA_ROOT_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(context.getString(R.string.app_name))
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .build(),
                ).build()
            MEDIA_RECENTS_ID -> createFolderItem(MEDIA_RECENTS_ID, context.getString(R.string.shelf_recents), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
            MEDIA_QUICK_PICKS_ID -> createFolderItem(MEDIA_QUICK_PICKS_ID, context.getString(R.string.shelf_quick_picks), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
            MEDIA_PLAYLISTS_ID -> createFolderItem(MEDIA_PLAYLISTS_ID, context.getString(R.string.playlists), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, isGrid = true)
            MEDIA_EXPLORE_ID -> createFolderItem(MEDIA_EXPLORE_ID, context.getString(R.string.explore), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            MEDIA_MORE_ID -> createFolderItem(MEDIA_MORE_ID, context.getString(R.string.library), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            MEDIA_LIKED_ID -> createFolderItem(MEDIA_LIKED_ID, context.getString(R.string.auto_liked), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
            MEDIA_DOWNLOADS_ID -> createFolderItem(MEDIA_DOWNLOADS_ID, context.getString(R.string.downloads))
            MEDIA_LOCAL_MUSIC_ID -> createFolderItem(MEDIA_LOCAL_MUSIC_ID, context.getString(R.string.local_music))
            "msg:login_required" -> createLoginPromptItem()
            MEDIA_RESUME_ID -> resumeItem() ?: unavailableItem(mediaId)
            MEDIA_PARTY_ID -> partyFolderItem() ?: unavailableItem(mediaId)
            MEDIA_PARTY_LISTENERS_ID -> partyInviteTile() ?: unavailableItem(mediaId)
            else -> {
                if (mediaId.startsWith("msg:")) {
                    createInfoItem(
                        mediaId,
                        context.getString(R.string.auto_unavailable_title),
                        context.getString(R.string.auto_unavailable_subtitle),
                    )
                } else {
                    val cached = songCache[mediaId]
                    if (cached != null) {
                        cached.toMediaItem()
                    } else if (mediaId.startsWith("playlist:") || mediaId.startsWith("browse:")) {
                        // The folder's real name when this session has shown it, from search or the playlist grid.
                        val browseId = mediaId.substringAfter(':')
                        searchRanked.values.asSequence().flatten().mapNotNull { (it as? SearchResult.Browse)?.item }.firstOrNull { it.browseId == browseId }
                            ?.let(::browseItemToGridItem)
                            ?: snapshotPlaylistCards().map(::shelfToGridPlaylistItem).firstOrNull { it.mediaId == mediaId }
                            ?: createGridPlaylistItem(
                                mediaId = mediaId,
                                title = context.getString(if (mediaId.contains("MPREb_")) R.string.song_info_album else R.string.playlists),
                                mediaType = if (mediaId.contains("MPREb_")) MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS else MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                            )
                    } else if (parseMoodMediaId(mediaId) != null) {
                        val title = cachedExplore?.second?.flatMap { it.items }
                            ?.firstOrNull { moodMediaId(it.browseId, it.params) == mediaId }?.title
                        createFolderItem(mediaId, title ?: context.getString(R.string.explore), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, isGrid = true)
                    } else {
                        unavailableItem(mediaId)
                    }
                }
            }
        }
        LibraryResult.ofItem(item.forCar(), null)
    }

    fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = scope.future(Dispatchers.IO) {
        val ranked = searchAll(query)
        storeSearchResults(query, ranked)
        // A hint only; the offline scan behind an empty result runs once, in onGetSearchResult.
        val count = ranked.size.coerceAtLeast(1)
        withContext(Dispatchers.Main) { session.notifySearchResultChanged(browser, query, count, params) }
        LibraryResult.ofVoid(params)
    }

    fun onGetSearchResult(
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.IO) {
        val justEmpty = SystemClock.elapsedRealtime() - (searchEmptyAt[query] ?: Long.MIN_VALUE / 2) < FAILURE_MEMO_MS
        val ranked = searchRanked[query]
            ?: if (justEmpty) emptyList() else searchAll(query).also { storeSearchResults(query, it) }
        val items = searchItems(query, ranked)
        LibraryResult.ofItemList(ImmutableList.copyOf(paginate(items, page, pageSize).withInlineCovers().map { it.forCar() }), params)
    }

    /** A tapped song row: the list it was browsed from, and where in it. */
    fun autoBrowseSelection(mediaId: String): Pair<AutoBrowseContext, Int> {
        val row = requireNotNull(parseAutoBrowseRowId(mediaId)) { "Invalid browse id" }
        val list = synchronized(autoBrowseContexts) { autoBrowseContexts[row.token] }
            ?: throw ExpiredBrowseContextException()
        if (list.cookie != null && list.cookie != Innertube.identity) throw ExpiredBrowseContextException()
        val index = row.index
        require(index in list.page.songs.indices) { "Invalid browse index" }
        return list to index
    }

    /** A Shuffle row's list, and the random song it starts from. */
    fun autoShuffleSelection(mediaId: String): Pair<AutoBrowseContext, Int> {
        val token = requireNotNull(parseAutoShuffleId(mediaId)) { "Invalid shuffle id" }.first
        val list = synchronized(autoBrowseContexts) { autoBrowseContexts[token] }
            ?: throw ExpiredBrowseContextException()
        if (list.cookie != null && list.cookie != Innertube.identity) throw ExpiredBrowseContextException()
        val index = shuffleStartIndex(list.page.songs) ?: throw NothingToPlayException()
        return list to index
    }

    /**
     * [mediaId]'s row again, from its list loaded afresh under the account signed in now:
     * the Shuffle row, or the row for the same song. A song no longer in that list plays on
     * its own if this run knows it; null when there's nothing to recover.
     */
    suspend fun refreshedRow(session: MediaSession, controller: MediaSession.ControllerInfo, mediaId: String): MediaItem? {
        val library = session as? MediaLibrarySession ?: return null
        val shuffle = parseAutoShuffleId(mediaId)
        val row = parseAutoBrowseRowId(mediaId)
        val rows = (shuffle?.second ?: row?.parentId)?.let { parent ->
            runCatching { onGetChildren(library, controller, parent, 0, Int.MAX_VALUE, null).await().value }.getOrNull()
        }.orEmpty()
        if (shuffle != null) return rows.firstOrNull { parseAutoShuffleId(it.mediaId) != null }
        val videoId = row?.videoId ?: return null
        return rows.firstOrNull { parseAutoBrowseRowId(it.mediaId)?.videoId == videoId }
            ?: songCache[videoId]?.toMediaItem()
    }

    /**
     * What a browser's request to play or queue [mediaItems] means in songs. Only
     * what resolved: an item with no stream would just stall the player.
     */
    suspend fun resolveMediaItems(mediaItems: List<MediaItem>): List<MediaItem> {
        val resolved = mutableListOf<MediaItem>()
        for (item in mediaItems) {
            val id = item.mediaId
            val searchQuery = item.requestMetadata.searchQuery
            when {
                // Adding one browsed track to an existing queue must resolve
                // the browser-only id too, without replacing that queue.
                id.startsWith(AUTO_BROWSE_PREFIX) -> {
                    val selection = runCatching { autoBrowseSelection(id) }.getOrNull()
                    if (selection != null) {
                        val (list, index) = selection
                        resolved.add(list.page.songs[index].toMediaItem())
                    }
                }
                !searchQuery.isNullOrBlank() -> {
                    resolved.addAll(voiceSongs(searchQuery).map { it.toMediaItem() })
                }
                id.startsWith("playlist:") -> {
                    val playlistId = id.removePrefix("playlist:")
                    val songs = try {
                        withTimeoutOrNull(3000L) {
                            YtMusicRepository.browseSongs("VL$playlistId").getOrNull()?.songs
                                ?: YtMusicRepository.browseSongs(playlistId).getOrNull()?.songs
                        } ?: emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                    songs.forEach { songCache[it.videoId] = it }
                    resolved.addAll(songs.map { it.toMediaItem() })
                }
                id.startsWith("browse:") -> {
                    val browseId = id.removePrefix("browse:")
                    val songs = try {
                        withTimeoutOrNull(3000L) {
                            YtMusicRepository.browseSongs(browseId).getOrNull()?.songs
                        } ?: emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                    songs.forEach { songCache[it.videoId] = it }
                    resolved.addAll(songs.map { it.toMediaItem() })
                }
                id == MEDIA_RESUME_ID -> {
                    LastPlayed.load()?.let { resolved.add(it.songs[it.index].toMediaItem()) }
                }
                id == MEDIA_ROOT_ID || id == MEDIA_RECENTS_ID -> {
                    val songs = cachedRecentsSongs().orEmpty()
                    resolved.addAll(songs.map { it.toMediaItem() })
                }
                id == MEDIA_QUICK_PICKS_ID -> {
                    val songs = cachedQuickPicksSongs().orEmpty()
                    resolved.addAll(songs.map { it.toMediaItem() })
                }
                id == MEDIA_LIKED_ID -> {
                    val songs = cachedLikedSongs().orEmpty()
                    if (songs.isNotEmpty()) {
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                }
                id == MEDIA_DOWNLOADS_ID -> {
                    val downloaded = Downloads.getDownloadedSongs(context)
                    downloaded.forEach { songCache[it.videoId] = it }
                    resolved.addAll(downloaded.map { it.toMediaItem() })
                }
                id == MEDIA_PLAYLISTS_ID -> {
                    val songs = try {
                        withTimeoutOrNull(2500L) {
                            val playlists = YtMusicRepository.userPlaylists().getOrNull() ?: emptyList()
                            val first = playlists.firstOrNull()
                            if (first != null) {
                                YtMusicRepository.browseSongs("VL${first.playlistId}").getOrNull()?.songs
                                    ?: YtMusicRepository.browseSongs(first.playlistId).getOrNull()?.songs
                            } else null
                        } ?: emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                    songs.forEach { songCache[it.videoId] = it }
                    resolved.addAll(songs.map { it.toMediaItem() })
                }
                id == MEDIA_LOCAL_MUSIC_ID -> {
                    val local = LocalMediaRepository.getLocalMusic(context)
                    local.forEach { songCache[it.videoId] = it }
                    resolved.addAll(local.map { it.toMediaItem() })
                }
                // A fully described queue item from the app itself: keep its tier, entry id
                // and source instead of rebuilding it from what car browsing cached.
                item.mediaMetadata.extras?.getString(EXTRA_QUEUE_ENTRY_ID) != null -> {
                    resolved.add(if (item.localConfiguration != null) item else item.toSong().toMediaItem())
                }
                songCache.containsKey(id) -> {
                    resolved.add(songCache[id]!!.toMediaItem())
                }
                item.localConfiguration != null -> {
                    resolved.add(item)
                }
                item.requestMetadata.mediaUri != null -> {
                    val uri = item.requestMetadata.mediaUri!!
                    val videoId = uri.getQueryParameter("v") ?: uri.lastPathSegment.orEmpty()
                    if (videoId.isNotEmpty() && !videoId.startsWith("http")) {
                        val cached = songCache[videoId]
                        if (cached != null) {
                            resolved.add(cached.toMediaItem())
                        } else {
                            resolved.add(
                                Song(
                                    videoId = videoId,
                                    title = item.mediaMetadata.title?.toString() ?: videoId,
                                    artist = item.mediaMetadata.artist?.toString() ?: context.getString(R.string.unknown_artist),
                                    thumbnailUrl = null,
                                ).toMediaItem(),
                            )
                        }
                    } else {
                        resolved.add(item.buildUpon().setUri(uri).build())
                    }
                }
                else -> {
                    val cached = songCache[id]
                    if (cached != null) {
                        resolved.add(cached.toMediaItem())
                    } else {
                        val song = item.toSong()
                        resolved.add(song.toMediaItem())
                    }
                }
            }
        }
        // Never the unresolved originals: they carry no stream, so the player would just stall.
        return resolved
    }

    /**
     * What a media button can start with nothing queued (a headset's play, a
     * car reconnecting): downloads first, being playable offline, then the
     * device's own music, then songs off the home feed. Each is capped: a play
     * button has no use for the whole collection. Not the home feed for System
     * UI's resume card ([isForPlayback] false), which only wants something to
     * show: no network fetch until someone presses play.
     */
    suspend fun resumptionFallback(isForPlayback: Boolean): MediaSession.MediaItemsWithStartPosition {
        val downloaded = Downloads.getDownloadedSongs(context)
        if (downloaded.isNotEmpty()) {
            val items = downloaded.take(BoundedQueuePlanner.MAX_PHYSICAL_CONTEXT).map { it.toMediaItem() }
            return MediaSession.MediaItemsWithStartPosition(ImmutableList.copyOf(items), 0, 0L)
        }

        val localSongs = LocalMediaRepository.getLocalMusic(context)
        if (localSongs.isNotEmpty()) {
            val items = localSongs.take(BoundedQueuePlanner.MAX_PHYSICAL_CONTEXT).map { it.toMediaItem() }
            return MediaSession.MediaItemsWithStartPosition(ImmutableList.copyOf(items), 0, 0L)
        }

        val fallbackSongs = if (!isForPlayback) emptyList() else try {
            withTimeoutOrNull(2500L) {
                // Songs only: a shelf's album or artist card has no stream, and the
                // player rejects an item without one.
                cachedHomeFeed()?.shelves?.flatMap { shelf ->
                    shelf.items.mapNotNull { it.toSongOrNull()?.toMediaItem() }
                }?.distinctBy { it.mediaId }
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (fallbackSongs.isNotEmpty()) {
            return MediaSession.MediaItemsWithStartPosition(ImmutableList.copyOf(fallbackSongs), 0, 0L)
        }

        // Empty instead of an unhandled exception, which would crash the service.
        return MediaSession.MediaItemsWithStartPosition(ImmutableList.of(), 0, 0L)
    }

    private fun buildContentStyleBundle(browsableHint: Int, playableHint: Int): Bundle =
        Bundle().apply {
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT, playableHint)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX, playableHint)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY, playableHint)
            putInt("android.media.extras.CONTENT_STYLE_BROWSABLE_HINT", browsableHint)
            putInt("android.media.extras.CONTENT_STYLE_PLAYABLE_HINT", playableHint)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", browsableHint)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", playableHint)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED, true)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED_AX, true)
        }

    private fun createGridPlaylistItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        artworkUrl: String? = null,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setArtworkUri(artworkUrl?.artworkAt(NOTIFICATION_ART_PX)?.let(Uri::parse))
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(mediaType)
                .setExtras(buildContentStyleBundle(CONTENT_STYLE_GRID_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                .build(),
        )
        .build()

    /**
     * Under an artist's own name every row saying that name again is noise: the album
     * says more, and a collaboration keeps its credits.
     */
    private fun MediaItem.onArtistPage(song: Song, artistName: String): MediaItem {
        val subtitle = song.albumName?.takeIf { it.isNotBlank() && it != song.title }
            ?: song.artist.takeUnless { it.equals(artistName, ignoreCase = true) }
        // Without a display title Media3 fills the row from title, artist and album in turn,
        // so the artist (or a single's own name) would come back as the subtitle.
        return buildUpon().setMediaMetadata(
            mediaMetadata.buildUpon().setDisplayTitle(song.title).setSubtitle(subtitle).build(),
        ).build()
    }

    private fun ShelfItem.isLikedMusic(): Boolean = browseId == "VLLM" || browseId == "LM"

    private fun shelfToGridPlaylistItem(playlist: ShelfItem): MediaItem {
        val browseId = playlist.browseId ?: "VL${playlist.videoId}"
        val mediaId = if (browseId.startsWith("VL")) "playlist:${browseId.removePrefix("VL")}" else "browse:$browseId"
        return createGridPlaylistItem(
            mediaId = mediaId,
            title = playlist.title,
            subtitle = playlist.subtitle,
            artworkUrl = playlist.thumbnailUrl,
        )
    }

    /** Songs and albums/artists/playlists in YouTube's own ranking, so a top-hit artist leads. */
    private suspend fun searchAll(query: String): List<SearchResult> {
        val safeQuery = query.trim().take(MAX_AUTO_SEARCH_QUERY_CHARS)
        if (safeQuery.isEmpty()) return emptyList()
        val results = try {
            withTimeoutOrNull(3_500L) {
                YtMusicRepository.search(safeQuery, SearchFilter.ALL).getOrNull()
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        return results.filter { it.song != null || it is SearchResult.Browse }
            .distinctBy { it.song?.videoId ?: (it as SearchResult.Browse).item.browseId }
    }

    private val SearchResult.song: Song?
        get() = (this as? SearchResult.Track)?.song ?: (this as? SearchResult.TopTrack)?.song

    private fun storeSearchResults(query: String, ranked: List<SearchResult>) {
        // An empty result is usually no signal: not cached (that would hide the real
        // one later), only remembered briefly so the result page doesn't search again.
        if (ranked.isEmpty()) {
            if (searchEmptyAt.size >= MAX_AUTO_SEARCH_CACHE_ENTRIES) searchEmptyAt.clear()
            searchEmptyAt[query] = SystemClock.elapsedRealtime()
            return
        }
        while (searchRanked.size >= MAX_AUTO_SEARCH_CACHE_ENTRIES) {
            searchRanked.remove(searchRanked.keys.firstOrNull() ?: break)
        }
        searchRanked[query] = ranked
        ranked.forEach { r -> r.song?.let { songCache[it.videoId] = it } }
    }

    /**
     * What the car lists for a search: YouTube's results, else matching downloads
     * and device files (which play with no signal), else a "No results" row.
     *
     * Sectioned with a header each; a header groups only consecutive rows, so results are
     * gathered by kind. A top artist or album leads on its own, then Songs, since a driver
     * mostly searches to play; the other kinds follow in YouTube's ranking. Gathering every
     * artist into the top hit's section put look-alike artists above the songs.
     */
    private suspend fun searchItems(query: String, ranked: List<SearchResult>): List<MediaItem> {
        val top = (ranked.firstOrNull() as? SearchResult.Browse)?.takeIf { it.song == null }
        val topTitle = when (top?.item?.type) {
            BrowseType.ARTIST -> R.string.top_artist
            BrowseType.ALBUM -> R.string.top_album
            else -> null
        }
        val lead = if (topTitle != null) listOf(topTitle to listOf<SearchResult>(top!!)) else emptyList()
        val rest = (if (topTitle != null) ranked.drop(1) else ranked).groupBy(::searchSectionOf).toList()
            .sortedBy { (section, _) -> if (section == R.string.songs) 0 else 1 }
        return (lead + rest).flatMap { (section, results) ->
            results.map { r ->
                val item = r.song?.toMediaItem() ?: browseItemToGridItem((r as SearchResult.Browse).item)
                section?.let { item.inGroup(context.getString(it)) } ?: item
            }
        }
            .ifEmpty { offlineMatches(query).map { it.toMediaItem() } }
            .ifEmpty { listOf(createInfoItem("msg:no_results", context.getString(R.string.no_results))) }
    }

    /** The section a search result is listed under; null for kinds with no heading of their own. */
    private fun searchSectionOf(result: SearchResult): Int? = when {
        result.song?.isPodcast == true -> R.string.episodes
        result.song != null -> R.string.songs
        else -> when ((result as SearchResult.Browse).item.type) {
            BrowseType.ARTIST -> R.string.artists
            BrowseType.ALBUM -> R.string.albums
            BrowseType.PLAYLIST -> R.string.playlists
            else -> null
        }
    }

    /** Android Auto's section header for consecutive rows sharing [title]. */
    private fun MediaItem.inGroup(title: String): MediaItem = buildUpon().setMediaMetadata(
        mediaMetadata.buildUpon().setExtras(
            Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply { putString(CONTENT_STYLE_GROUP_TITLE, title) },
        ).build(),
    ).build()

    /** Downloads and device files whose title and artist hold every word of [query]. */
    private suspend fun offlineMatches(query: String): List<Song> {
        if (query.isBlank()) return emptyList()
        return (Downloads.getDownloadedSongs(context) + LocalMediaRepository.getLocalMusic(context))
            .filter { offlineQueryMatches(query, it.title, it.artist) }
            // Best first: voice plays the top row, and "One by U2" should mean U2's One.
            .sortedByDescending { offlineMatchScore(query, it.title, it.artist) }
            .distinctBy { it.videoId }
            .take(MAX_AUTO_PAGE_SIZE)
            .onEach { songCache[it.videoId] = it }
    }

    /**
     * A voice request's queue. "Play <artist|album|playlist>" plays that top hit's
     * songs; anything else, a song search; with no signal, matching offline songs.
     */
    private suspend fun voiceSongs(query: String): List<Song> = coroutineScope {
        val songSearch = async {
            withTimeoutOrNull(3000L) {
                runCatching { YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull() }.getOrNull()
                    ?.mapNotNull { (it as? SearchResult.Track)?.song }
            }.orEmpty()
        }
        val ranked = searchRanked[query] ?: searchAll(query).also { storeSearchResults(query, it) }
        val topHit = (ranked.firstOrNull() as? SearchResult.Browse)?.item
        val fromTopHit = topHit?.let { browsePage(it.browseId).first?.songs }.orEmpty()
        if (fromTopHit.isNotEmpty()) songSearch.cancel()
        fromTopHit.ifEmpty { songSearch.await() }
            .ifEmpty { offlineMatches(query) }
            .onEach { songCache[it.videoId] = it }
    }

    private val browsePages = ShortLivedCache<String, Pair<YtMusicRepository.SongPage, String?>>(
        ttlMs = 60_000L,
        maxEntries = 8,
        now = SystemClock::elapsedRealtime,
    )

    /** [fetchBrowsePage], served again for a minute: the car often goes back and reopens a list. */
    private suspend fun browsePage(id: String, browseId: String = id): Pair<YtMusicRepository.SongPage?, String?> {
        // Keyed by account too, so a switch never shows the last account's list (VLLM, private
        // playlists); and only kept if the account didn't change during the fetch.
        val identity = Innertube.identity
        val key = "$identity|$id|$browseId"
        browsePages.get(key)?.let { return it }
        val (page, artistName, complete) = fetchBrowsePage(id, browseId)
        // A blip's empty page or an artist's top-songs fallback is worth retrying on the next open.
        if (complete && page != null && page.songs.isNotEmpty() && identity == Innertube.identity) {
            browsePages.put(key, page to artistName)
        }
        return page to artistName
    }

    /**
     * A browse folder's first page of songs, the artist's name when [id] is an
     * artist, and false when the page is only a fallback; a null page when it
     * didn't load in time.
     */
    private suspend fun fetchBrowsePage(id: String, browseId: String): Triple<YtMusicRepository.SongPage?, String?, Boolean> {
        var artistName: String? = null
        var complete = true
        val page = withTimeoutOrNull(2500L) {
            // An artist has no track list of its own: its landing page links one,
            // and carries its top songs meanwhile.
            if (id.startsWith("UC")) {
                val landing = YtMusicRepository.artistLanding(id).getOrNull() ?: return@withTimeoutOrNull null
                artistName = landing.name
                landing.moreSongsBrowseId
                    ?.let { withTimeoutOrNull(1500L) { YtMusicRepository.browseSongs(it).getOrNull() } }
                    ?.takeIf { it.songs.isNotEmpty() }
                    ?: YtMusicRepository.SongPage(landing.songs, null).also { complete = false }
            } else {
                YtMusicRepository.browseSongs(browseId).getOrNull()
                    ?: if (browseId != id) YtMusicRepository.browseSongs(id).getOrNull() else null
            }
        }
        return Triple(page, artistName, complete)
    }

    private fun browseItemToGridItem(item: BrowseItem): MediaItem = createGridPlaylistItem(
        mediaId = "browse:${item.browseId}",
        title = item.title,
        subtitle = item.subtitle,
        artworkUrl = item.thumbnailUrl,
        mediaType = when (item.type) {
            BrowseType.ALBUM -> MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS
            BrowseType.ARTIST -> MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS
            else -> MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS
        },
    )

    /**
     * How a folder's songs are laid out. Quick picks and Recents are for browsing by eye,
     * so a grid of large covers; everything long (Liked songs, playlists, downloads)
     * stays a list, which reads and scrolls better past a screenful.
     */
    private fun playableStyleFor(folderId: String): Int =
        if (folderId == MEDIA_QUICK_PICKS_ID || folderId == MEDIA_RECENTS_ID) CONTENT_STYLE_GRID_ITEM_HINT_VALUE
        else CONTENT_STYLE_LIST_ITEM_HINT_VALUE

    private fun createFolderItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        isGrid: Boolean = false,
    ): MediaItem {
        val style = if (isGrid) CONTENT_STYLE_GRID_ITEM_HINT_VALUE else CONTENT_STYLE_LIST_ITEM_HINT_VALUE
        val extras = buildContentStyleBundle(style, playableStyleFor(mediaId))
        // Root tabs and Library's rows draw an icon beside their label on the head unit.
        val icon = when (mediaId) {
            MEDIA_QUICK_PICKS_ID -> R.drawable.ic_auto_tab_quick_picks
            MEDIA_RECENTS_ID -> R.drawable.ic_auto_tab_recent
            MEDIA_LIKED_ID -> R.drawable.ic_auto_tab_liked
            MEDIA_MORE_ID -> R.drawable.ic_auto_tab_library
            MEDIA_PLAYLISTS_ID -> R.drawable.ic_auto_row_playlists
            MEDIA_EXPLORE_ID -> R.drawable.ic_auto_row_explore
            MEDIA_DOWNLOADS_ID -> R.drawable.ic_auto_row_downloads
            MEDIA_LOCAL_MUSIC_ID -> R.drawable.ic_auto_row_on_device
            MEDIA_PARTY_ID -> R.drawable.ic_auto_row_party
            else -> null
        }
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(icon?.let { Uri.parse("android.resource://${context.packageName}/$it") })
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(if (isGrid && mediaType == MediaMetadata.MEDIA_TYPE_FOLDER_MIXED) MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS else mediaType)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private fun ShelfItem.toSongOrNull(): Song? {
        val id = videoId ?: return null
        return Song(
            videoId = id,
            title = title,
            artist = InnertubeParser.artistFromSubtitle(subtitle),
            thumbnailUrl = thumbnailUrl,
        )
    }

    private fun createLoginPromptItem(): MediaItem =
        createInfoItem("msg:login_required", context.getString(R.string.auto_login_title), context.getString(R.string.auto_login_subtitle))

    private fun createInfoItem(mediaId: String, title: String, subtitle: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(false)
                    .setIsPlayable(false)
                    .setExtras(
                        buildContentStyleBundle(CONTENT_STYLE_LIST_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE).apply {
                            // Always a row, even in a grid folder (Quick picks, the party): as a tile
                            // it's a cover-sized warning sign with its words cut off.
                            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, CONTENT_STYLE_LIST_ITEM_HINT_VALUE)
                        },
                    )
                    .build(),
            )
            .build()

    /**
     * The party, SharePlay-style: first a large tile with the invite QR, so a passenger
     * can scan it off the car screen and join from their own phone; then who's listening.
     */
    private fun partyItems(): List<MediaItem> =
        if (!ListenTogether.state.value.inParty) listOf(createInfoItem("msg:party_ended", context.getString(R.string.auto_party_ended)))
        else listOfNotNull(partyInviteTile()) + partyListeners()

    /** Library's party row, with how many are listening; null when there's no party. */
    private fun partyFolderItem(): MediaItem? {
        val state = ListenTogether.state.value
        if (!state.inParty) return null
        val listening = if (state.connection != ListenTogether.Connection.LIVE) {
            context.getString(R.string.listen_together_reconnecting)
        } else {
            context.getString(R.string.listen_together_listening, state.members.size, state.maxMembers)
        }
        return createFolderItem(MEDIA_PARTY_ID, context.getString(R.string.listen_together), subtitle = listening, mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, isGrid = true)
    }

    private fun partyInviteTile(): MediaItem? {
        val code = ListenTogether.state.value.code ?: return null
        return MediaItem.Builder()
            .setMediaId(MEDIA_PARTY_LISTENERS_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    // Short enough not to be cut off under a grid tile.
                    .setTitle(context.getString(R.string.listen_together_scan_qr))
                    .setSubtitle(code)
                    .setArtworkUri(Uri.parse(CarArtwork.QR_PREFIX + ListenTogether.inviteLink(code)))
                    // Browsable so the car draws it as a grid tile, big enough to scan; it opens the listeners.
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setExtras(buildContentStyleBundle(CONTENT_STYLE_LIST_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                    .build(),
            )
            .build()
    }

    /** Who's in the party: Host, You and Away as the phone's member list shows them. */
    private fun partyListeners(): List<MediaItem> {
        val state = ListenTogether.state.value
        if (!state.inParty) return emptyList()
        return state.members.map { member ->
            val tags = listOfNotNull(
                context.getString(R.string.listen_together_host).takeIf { member.isHost },
                context.getString(R.string.listen_together_you).takeIf { member.memberId == state.you?.memberId },
                context.getString(R.string.listen_together_away).takeIf { !member.connected },
            )
            val row = createInfoItem("msg:party_member|${member.memberId}", member.displayName, tags.joinToString(" · ").ifEmpty { null })
            // An info row, so a list row under the QR's tile: a name with a small avatar.
            row.buildUpon()
                .setMediaMetadata(row.mediaMetadata.buildUpon().setArtworkUri(member.avatarUrl?.let(Uri::parse)).build())
                .build()
        }
    }

    private fun resumeItem(): MediaItem? = LastPlayed.load()?.let {
        it.songs[it.index].toMediaItem().buildUpon().setMediaId(MEDIA_RESUME_ID).build()
    }

    private fun loadFailedItem(id: String): MediaItem = createInfoItem(
        "msg:load_failed|$id",
        context.getString(R.string.auto_unavailable_title),
        context.getString(R.string.auto_empty_playlists_subtitle),
    )

    private fun unavailableItem(id: String): MediaItem = createInfoItem(
        "msg:unavailable|$id",
        context.getString(R.string.auto_unavailable_title),
        context.getString(R.string.auto_unavailable_subtitle),
    )

    /**
     * The first [INLINE_COVERS] rows with their cover inside them, [INLINE_COVER_PX] square.
     * Android Auto draws a row's own bitmap at full size, but a cover it loads from a URI (the
     * provider's) comes out at about a third of the tile: blocky in its grids, whatever size the
     * provider serves. A cover not ready within [INLINE_COVER_TIMEOUT_MS] leaves its row with
     * the URI alone, as before.
     */
    private suspend fun List<MediaItem>.withInlineCovers(): List<MediaItem> = coroutineScope {
        mapIndexed { index, item ->
            val url = item.mediaMetadata.artworkUri?.toString()?.takeIf {
                index < INLINE_COVERS && !it.startsWith(CarArtwork.QR_PREFIX) && CarArtwork.register(it) != null
            }
            async {
                val bytes = url?.let {
                    withTimeoutOrNull(INLINE_COVER_TIMEOUT_MS) {
                        runCatching { CarArtwork.coverBytes(context, it, INLINE_COVER_PX) }.getOrNull()
                    }
                }
                if (bytes == null) item
                else item.buildUpon()
                    .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build())
                    .build()
            }
        }.awaitAll()
    }

    /** A remote cover swapped for [CarArtworkProvider]'s, the only kind a car's browse screen draws. */
    private fun MediaItem.forCar(): MediaItem {
        val key = mediaMetadata.artworkUri?.toString()?.let { it.artworkAt(CarArtwork.sizePx) ?: it }
            ?.let(CarArtwork::register)
        val explicit = mediaMetadata.extras?.getBoolean(EXTRA_EXPLICIT) == true
        // toMediaItem points a track that is on disk at its file, so this means "plays with no
        // signal" wherever the row came from: Downloads, device files, offline Quick picks, search.
        val offline = localConfiguration?.uri?.scheme.let { it == "file" || it == "content" }
        if (key == null && !explicit && !offline) return this
        val metadata = mediaMetadata.buildUpon()
        if (key != null) metadata.setArtworkUri(Uri.parse("content://${context.packageName}.carart/$key"))
        // The car's own badges; it can't read the app's private extras.
        if (explicit || offline) {
            metadata.setExtras(
                Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply {
                    if (explicit) putLong(MediaConstants.EXTRAS_KEY_IS_EXPLICIT, MediaConstants.EXTRAS_VALUE_ATTRIBUTE_PRESENT)
                    if (offline) putLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS, MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED)
                },
            )
        }
        return buildUpon().setMediaMetadata(metadata.build()).build()
    }

    companion object {
        /**
         * One page of a browse list as a media browser asks for it: [page] counts
         * from zero, a page past the end is empty, and no page is longer than
         * [MAX_AUTO_PAGE_SIZE] whatever the browser asks for.
         *
         * A page starts where the browser's own arithmetic says it does, at
         * `page * pageSize`; only its length is capped. Starting it at a
         * multiple of the cap instead handed a browser that asked for pages of
         * 500 items it already had.
         */
        fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
            if (page < 0 || pageSize <= 0 || items.isEmpty()) return emptyList()
            val safePageSize = pageSize.coerceAtMost(MAX_AUTO_PAGE_SIZE)
            val fromLong = page.toLong() * pageSize.toLong()
            if (fromLong >= items.size.toLong()) return emptyList()
            val from = fromLong.toInt()
            val to = (fromLong + safePageSize).coerceAtMost(items.size.toLong()).toInt()
            return items.subList(from, to)
        }

        const val MEDIA_ROOT_ID = "root"
        const val MEDIA_RECENTS_ID = "recents"
        const val MEDIA_QUICK_PICKS_ID = "quick_picks"
        const val MEDIA_PLAYLISTS_ID = "playlists"
        const val MEDIA_MORE_ID = "more"
        const val MEDIA_LIKED_ID = "liked"
        const val MEDIA_DOWNLOADS_ID = "downloads"
        const val MEDIA_LOCAL_MUSIC_ID = "local_music"
        /** Library's Explore: YouTube's moods & genres. */
        const val MEDIA_EXPLORE_ID = "explore"
        /** System UI's resume card: the recent root, and the one song it plays. */
        const val MEDIA_RESUME_ID = "resume"
        const val MEDIA_PARTY_ID = "party"
        const val MEDIA_PARTY_LISTENERS_ID = "party_listeners"
        /** A song row in a browsed list; see [autoBrowseRowId]. */
        const val AUTO_BROWSE_PREFIX = "auto-browse:"
        /** A song list's Shuffle row: this prefix and the list's browse-context token. */
        const val AUTO_SHUFFLE_PREFIX = "auto-shuffle:"
        const val MAX_AUTO_PAGE_SIZE = 50
        const val MAX_AUTO_SEARCH_QUERY_CHARS = 200
        const val MAX_AUTO_SEARCH_CACHE_ENTRIES = 20
        /** Browsed lists a tapped row can still play from; the oldest goes first. */
        const val MAX_AUTO_BROWSE_CONTEXTS = 32
        /** How long a failed fetch is trusted before trying again. */
        const val FAILURE_MEMO_MS = 15_000L
        /** Rows per page that carry their cover inline; a car's first screens, not a whole library. */
        const val INLINE_COVERS = 20
        /** Fills a grid tile at 160 and 240 dpi: Android Auto draws a 256px cover short of a 166px tile. */
        const val INLINE_COVER_PX = 320
        const val INLINE_COVER_TIMEOUT_MS = 1_500L
        /** Android Auto's root hint: the pixel size it draws browse artwork at. */
        const val MEDIA_ART_SIZE_HINT = "android.media.extras.MEDIA_ART_SIZE_HINT_PIXELS"
        /** Android Auto's own version of that hint, which is what it actually sends. */
        const val AUTO_BROWSER_ICON_SIZE = "com.google.android.gms.car.media.BrowserIconSize"
        /** Android Auto's section header for consecutive browse rows. */
        const val CONTENT_STYLE_GROUP_TITLE = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"

        // Android Auto Content Style Hints
        const val EXTRA_CONTENT_STYLE_SUPPORTED = "android.media.browse.extra.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_CONTENT_STYLE_SUPPORTED_AX = "androidx.media.contentstyle.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.extra.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.extra.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX = "androidx.media.contentstyle.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX = "androidx.media.contentstyle.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY = "androidx.media.utils.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY = "androidx.media.utils.CONTENT_STYLE_PLAYABLE_HINT"
        const val CONTENT_STYLE_LIST_ITEM_HINT_VALUE = 1
        const val CONTENT_STYLE_GRID_ITEM_HINT_VALUE = 4
    }
}

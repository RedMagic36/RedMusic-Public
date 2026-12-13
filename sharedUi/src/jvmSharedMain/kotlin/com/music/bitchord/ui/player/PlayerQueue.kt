package com.music.bitchord.ui.player

import com.music.bitchord.ui.components.trackArtSize
import androidx.compose.ui.layout.ContentScale
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.components.ExplicitSongTitle
import com.music.bitchord.ui.components.menuAnchor

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.alpha
import kotlin.math.abs
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import coil3.compose.AsyncImage
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.utils.sheetBoundLeftover
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.autoplaySectionStart
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Swallows whatever scroll the queue list itself didn't use. The player is a
 * ModalBottomSheet, and the sheet's own nested-scroll handler reads that
 * leftover as "drag me down" — so scrolling the queue would slide the player
 * away. Consuming it here keeps the gesture inside the list. Only a finger's
 * leftover, though: a fling's is handed back, or a fling that has reached the
 * end of the queue never learns that it has — see [sheetBoundLeftover].
 *
 * A downward *fling* has to be caught in the pre-phase, before the sheet sees
 * it, but only at the top of the list — otherwise the queue could never fling.
 */
internal fun keepScrollInList(listState: LazyListState) = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = sheetBoundLeftover(available, source)

    override suspend fun onPreFling(available: Velocity): Velocity =
        if (available.y > 0f && !listState.canScrollBackward) available else Velocity.Zero

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

/**
 * How a queue row moves when the running order changes under it.
 *
 * Placement only — the fades are off deliberately. A row Compose treats as
 * removed or inserted goes on being drawn at the slot it used to hold for as
 * long as it takes to fade, and a queue row's background is transparent: the
 * fading copy and whichever row is sliding through that slot both draw their
 * title and artist into the same few pixels, which reads as one song's name
 * printed over another's rather than as anything moving. Without the fades a
 * row that leaves is gone the moment it leaves, so movement is the only thing
 * left to see.
 *
 * Bounded rather than the default spring for a related reason: every track
 * change moves the section boundary — see [autoplaySectionStart] — so the
 * newly current row and the AutoPlay heading trade places, and a low-stiffness
 * spring is still visibly settling that trade long after the track changed.
 */
private val QUEUE_ROW_MOTION = tween<IntOffset>(durationMillis = 200, easing = FastOutSlowInEasing)

/** Softens the list where it meets the header and the scrubber. */
internal fun Modifier.fadingEdges(): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val fade = 28.dp.toPx()
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.Black),
                startY = 0f,
                endY = fade,
            ),
            blendMode = BlendMode.DstIn,
        )
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Black, Color.Transparent),
                startY = size.height - fade,
                endY = size.height,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/** One track in [InlineQueue], and where it sits in the player's timeline. */
internal data class QueueTrack(val timelineIndex: Int, val song: Song, val key: String)

/** The groups a queue row can be dragged within; a drag never leaves its own. */
internal enum class QueueSection { USER, CONTEXT, AUTOPLAY }

/** The queue as [InlineQueue] lists it: what's playing, then each section in running order. */
internal class QueueTracks(
    val nowPlaying: QueueTrack?,
    val user: List<QueueTrack>,
    val context: List<QueueTrack>,
    val autoplay: List<QueueTrack>,
    val history: List<QueueTrack> = emptyList(),
) {
    operator fun get(section: QueueSection): List<QueueTrack> = when (section) {
        QueueSection.USER -> user
        QueueSection.CONTEXT -> context
        QueueSection.AUTOPLAY -> autoplay
    }

    companion object {
        val EMPTY = QueueTracks(null, emptyList(), emptyList(), emptyList())
    }
}

internal fun splitQueue(queue: List<Song>, currentIndex: Int, showHistory: Boolean = false): QueueTracks {
    if (currentIndex !in queue.indices) return QueueTracks.EMPTY
    // Keyed by the entry's own id, so a row keeps its identity through a reorder.
    // Entries without one (a party's tracks, a queue restored from before ids
    // existed) fall back to the song plus how many times it has come up so far
    // — never its position, which changes on every swap and would end the drag.
    val seen = HashMap<String, Int>()
    val occurrence = IntArray(queue.size) { i ->
        val id = queue[i].videoId
        seen.getOrDefault(id, 0).also { seen[id] = it + 1 }
    }
    // A lazy list throws on a repeated key, and two rows can share an entry id
    // (a queue restored twice, an add replayed); the repeat gets a suffix
    // instead of taking the whole player down.
    val usedKeys = HashSet<String>()
    fun track(index: Int, prefix: String): QueueTrack {
        val song = queue[index]
        val base = prefix + "_" + (song.queueEntryId ?: "${song.videoId}#${occurrence[index]}")
        var key = base
        var repeat = 1
        while (!usedKeys.add(key)) key = base + "~" + repeat++
        return QueueTrack(index, song, key)
    }
    val user = ArrayList<QueueTrack>()
    val context = ArrayList<QueueTrack>()
    val autoplay = ArrayList<QueueTrack>()
    for (index in currentIndex + 1 until queue.size) {
        when (queue[index].queueTier) {
            QueueTier.USER_QUEUE -> user += track(index, "user")
            QueueTier.CONTEXT -> context += track(index, "context")
            QueueTier.AUTOPLAY -> autoplay += track(index, "autoplay")
        }
    }
    val history = if (showHistory) (0 until currentIndex).map { track(it, "history") } else emptyList()
    return QueueTracks(track(currentIndex, "np"), user, context, autoplay, history)
}

/** Placement-only item motion; see [QUEUE_ROW_MOTION]. */
private fun LazyItemScope.queueMotion(): Modifier =
    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = QUEUE_ROW_MOTION)

/** The live queue, in the player itself. */
@Composable
internal fun InlineQueue(
    queue: List<Song>,
    currentIndex: Int,
    autoplayEnabled: Boolean,
    /**
     * Read-only: the party's running order is the host's while this is set, so
     * the queue is here to be looked at and scrolled, not worked.
     */
    controlsLocked: Boolean,
    onJumpTo: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onClear: () -> Unit,
    /**
     * Takes the rows picked in Select out together, by timeline index. Null
     * leaves the queue without Select. Undo is the host's: see [undoNotice].
     */
    onRemoveRows: ((List<Int>) -> Unit)? = null,
    /**
     * Files songs in a playlist: the rows picked in Select, or one row swiped
     * to the right. Null leaves both out.
     */
    onAddRowsToPlaylist: ((List<Song>) -> Unit)? = null,
    /** Downloads the picked rows' songs; null leaves that action out. */
    onDownloadRows: ((List<Song>) -> Unit)? = null,
    /** The last removal, while it can still be taken back. */
    undoNotice: QueueUndoNotice? = null,
    onScrollingChange: (Boolean) -> Unit = {},
    onDragActiveChange: (Boolean) -> Unit = {},
    /** Phone only: let queue scrolling dismiss/restore the lower half player. */
    collapsePlayerOnScroll: Boolean = false,
    onRevealPlayer: () -> Unit = {},
    onHidePlayer: () -> Unit = {},
    shuffleEnabled: Boolean = false,
    onToggleShuffle: (() -> Unit)? = null,
    repeatMode: Int = 0,
    onCycleRepeat: (() -> Unit)? = null,
    onToggleAutoplay: (() -> Unit)? = null,
    onOpenSleepTimer: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect(onScrollingChange)
    }
    val keepScroll = remember(listState) { keepScrollInList(listState) }
    val controlsOnScroll = rememberPlayerControlsOnScroll(
        enabled = collapsePlayerOnScroll,
        onReveal = onRevealPlayer,
        onHide = onHidePlayer,
    )
    val showHistory by PlayerSettings.showQueueHistory.collectAsStateWithLifecycle()
    var reorderLocked by remember { mutableStateOf(true) }
    val effectiveLocked = controlsLocked || reorderLocked
    val tracks = remember(queue, currentIndex, showHistory) { splitQueue(queue, currentIndex, showHistory) }
    val drag = rememberQueueDrag(listState, tracks, onMove, onDragActiveChange)
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    // Owned here, not by the rows, so scrolling never drops a pick.
    val selection = remember { QueueSelectionState() }
    val selectable = remember(tracks) { tracks.selectable }
    val selecting = selection.active
    val addToPlaylist: ((Song) -> Unit)? = onAddRowsToPlaylist?.let { add -> { song -> add(listOf(song)) } }
    // Rows that left the queue leave the selection, and a party host taking the
    // controls ends it: the queue is theirs to edit then.
    LaunchedEffect(selectable, controlsLocked) {
        selection.retain(selectable)
        if (controlsLocked) selection.clear()
    }
    // Back leaves Select before it leaves the queue.
    PlayerBackHandler(enabled = selecting) { selection.clear() }
    val nowPlaying = tracks.nowPlaying
    val contextSong = tracks.context.firstOrNull()?.song
    val contextTitle = contextSong?.playbackSource?.takeIf { it.isNotBlank() }
        ?: contextSong?.albumName?.takeIf { it.isNotBlank() }
        ?: nowPlaying?.song?.playbackSource?.takeIf { it.isNotBlank() }
        ?: nowPlaying?.song?.albumName?.takeIf { it.isNotBlank() }

    // Keep Now playing in view; history is available by scrolling upwards.
    // Include the entry key because trimming history can leave the index unchanged.
    var hasScrolledOnce by remember { mutableStateOf(false) }
    LaunchedEffect(currentIndex, nowPlaying?.key, showHistory) {
        val nowPlayingRow = if (tracks.history.isEmpty()) 0 else tracks.history.size + 1
        val scrolledAway = listState.firstVisibleItemIndex != nowPlayingRow || listState.firstVisibleItemScrollOffset != 0
        if (!selection.active && drag.held == null && nowPlaying != null && scrolledAway) {
            if (hasScrolledOnce) {
                listState.animateScrollToItem(nowPlayingRow)
            } else {
                listState.scrollToItem(nowPlayingRow)
                hasScrolledOnce = true
            }
        }
    }

    Column(modifier.fillMaxWidth()) {
        QueueStadiumControls(
            shuffleEnabled = shuffleEnabled,
            onToggleShuffle = onToggleShuffle,
            repeatMode = repeatMode,
            onCycleRepeat = onCycleRepeat,
            autoplayEnabled = autoplayEnabled,
            onToggleAutoplay = onToggleAutoplay,
            onOpenSleepTimer = onOpenSleepTimer,
            reorderLocked = reorderLocked,
            onToggleReorderLock = { reorderLocked = !reorderLocked },
            controlsLocked = controlsLocked,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (selecting) {
                    stringResource(Res.string.queue_selected_count, selection.selected(selectable).size)
                } else {
                    stringResource(Res.string.queue)
                },
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selecting) {
                QueueHeaderButton(
                    text = stringResource(Res.string.queue_select_all),
                    enabled = selectable.isNotEmpty(),
                    onClick = { selection.selectAll(selectable) },
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = selection::clear),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(Res.string.queue_close_selection),
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            } else {
                if (onRemoveRows != null && selectable.isNotEmpty()) {
                    QueueHeaderButton(
                        text = stringResource(Res.string.queue_select),
                        enabled = !controlsLocked,
                        onClick = {
                            drag.held?.let { drag.end(it.key) }
                            selection.start()
                        },
                    )
                }
                if (tracks.user.isNotEmpty()) {
                    QueueClearButton(MaterialTheme.typography.titleMedium, controlsLocked, onClear)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                // Whatever the bars under the list leave, so they stay on screen.
                .weight(1f, fill = false)
                .fillMaxWidth()
                .bleedHorizontally(PLAYER_GUTTER)
                .fadingEdges(),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    // Without this the sheet treats the list's leftover scroll as a
                    // drag on itself and slides the whole player away.
                    .nestedScroll(keepScroll)
                    .then(if (collapsePlayerOnScroll) Modifier.nestedScroll(controlsOnScroll) else Modifier),
                contentPadding = PaddingValues(horizontal = PLAYER_GUTTER),
            ) {
                if (tracks.history.isNotEmpty()) {
                    item(key = "header-history") {
                        QueueHeading(
                            title = stringResource(Res.string.previously_played),
                            modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                        )
                    }
                    items(tracks.history, key = { it.key }) { track ->
                        InlineQueueRow(
                            song = track.song,
                            isCurrent = false,
                            onClick = { if (selecting) selection.toggle(track) else onJumpTo(track.timelineIndex) },
                            onRemove = { onRemove(track.timelineIndex) },
                            locked = controlsLocked,
                            onAddToPlaylist = addToPlaylist?.let { add -> { add(track.song) } },
                            selected = if (selecting) selection.isSelected(track) else null,
                            modifier = queueMotion(),
                        )
                    }
                }
                if (nowPlaying != null) {
                    item(key = "header-now-playing") {
                        QueueHeading(
                            title = stringResource(Res.string.now_playing),
                            modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                        )
                    }
                    item(key = nowPlaying.key) {
                        InlineQueueRow(
                            song = nowPlaying.song,
                            isCurrent = true,
                            onClick = { onJumpTo(nowPlaying.timelineIndex) },
                            onRemove = { onRemove(nowPlaying.timelineIndex) },
                            // What's playing can't be picked; Select leaves it be.
                            locked = controlsLocked || selecting,
                            modifier = queueMotion(),
                        )
                    }
                }
                if (tracks.user.isNotEmpty()) {
                    item(key = "header-user-queue") {
                        QueueHeading(
                            title = stringResource(Res.string.next_in_queue),
                            modifier = Modifier.padding(top = 16.dp, bottom = 6.dp).then(queueMotion()),
                        ) {
                            QueueClearButton(MaterialTheme.typography.labelLarge, controlsLocked, onClear)
                        }
                    }
                    queueSection(tracks.user, QueueSection.USER, drag, effectiveLocked, onJumpTo, onRemove, selection, addToPlaylist)
                }
                if (tracks.context.isNotEmpty()) {
                    item(key = "header-context") {
                        QueueHeading(
                            title = if (contextTitle != null) {
                                stringResource(Res.string.next_from, contextTitle)
                            } else {
                                stringResource(Res.string.queue)
                            },
                            modifier = Modifier.padding(top = 16.dp, bottom = 6.dp).then(queueMotion()),
                        )
                    }
                    queueSection(tracks.context, QueueSection.CONTEXT, drag, controlsLocked, onJumpTo, onRemove, selection, addToPlaylist)
                }
                if (autoplayEnabled || tracks.autoplay.isNotEmpty()) {
                    item(key = "autoplay-heading") {
                        AutoplayHeading(hasTracks = tracks.autoplay.isNotEmpty(), modifier = queueMotion())
                    }
                    queueSection(tracks.autoplay, QueueSection.AUTOPLAY, drag, controlsLocked, onJumpTo, onRemove, selection, addToPlaylist)
                }
            }
            // The held row, drawn over the list where the finger is. Positioned
            // from the finger alone, so nothing the list does underneath — a
            // swap, a relayout, a scroll — can move it.
            drag.held?.let { held ->
                Box(Modifier.matchParentSize().padding(horizontal = PLAYER_GUTTER)) {
                    InlineQueueRow(
                        song = held.song,
                        isCurrent = false,
                        onClick = {},
                        onRemove = {},
                        draggable = true,
                        lifted = true,
                        modifier = Modifier.offset { IntOffset(0, drag.heldTop.roundToInt()) },
                    )
                }
            }
        }
        QueueUndoBar(undoNotice.takeUnless { selecting }, reduceAnimation)
        QueueSelectionBar(
            visible = selecting,
            selectedCount = selection.selected(selectable).size,
            reduceAnimation = reduceAnimation,
            canAddToPlaylist = onAddRowsToPlaylist != null,
            canDownload = onDownloadRows != null,
            onAction = { action ->
                val picked = selection.selected(selectable)
                if (picked.isNotEmpty()) {
                    haptics.play(Haptic.Tap)
                    when (action) {
                        QueueBulkAction.PLAYLIST -> onAddRowsToPlaylist?.invoke(picked.map { it.song })
                        QueueBulkAction.DOWNLOAD -> onDownloadRows?.invoke(picked.map { it.song })
                        QueueBulkAction.REMOVE -> onRemoveRows?.invoke(picked.map { it.timelineIndex })
                    }
                    selection.clear()
                }
            },
        )
    }
}

/**
 * One section's rows. The row being dragged stays in the list as an invisible
 * stand-in: it keeps the gesture and trades slots with its neighbours, which
 * slide aside, while the copy the user sees is drawn over the list by
 * [InlineQueue].
 */
private fun LazyListScope.queueSection(
    rows: List<QueueTrack>,
    section: QueueSection,
    drag: QueueDrag,
    locked: Boolean,
    onJumpTo: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    selection: QueueSelectionState,
    onAddToPlaylist: ((Song) -> Unit)?,
) {
    items(rows, key = { it.key }) { track ->
        val held = drag.held?.key == track.key
        if (held) {
            // Scrolled far enough to be disposed, the row takes its gesture
            // with it and neither drag-end callback runs — end the drag here.
            DisposableEffect(Unit) { onDispose { drag.end(track.key) } }
        }
        val selecting = selection.active
        InlineQueueRow(
            song = track.song,
            isCurrent = false,
            onClick = { if (selecting) selection.toggle(track) else onJumpTo(track.timelineIndex) },
            onRemove = { onRemove(track.timelineIndex) },
            locked = locked,
            onAddToPlaylist = onAddToPlaylist?.let { add -> { add(track.song) } },
            selected = if (selecting) selection.isSelected(track) else null,
            draggable = !locked && !selecting,
            onDragStart = { drag.start(track.key, section) },
            onDrag = drag::drag,
            onDragEnd = { drag.end(track.key) },
            modifier = if (held) Modifier.alpha(0f) else queueMotion(),
        )
    }
}

@Composable
private fun QueueHeading(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.75f),
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@Composable
private fun QueueHeaderButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = Color.White.copy(alpha = if (enabled) 0.75f else 0.25f),
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun QueueClearButton(style: TextStyle, locked: Boolean, onClear: () -> Unit) {
    Text(
        text = stringResource(Res.string.clear),
        style = style,
        color = Color.White.copy(alpha = if (locked) 0.25f else 0.75f),
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .clickable(enabled = !locked, onClick = onClear)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun AutoplayHeading(hasTracks: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            BitChordIcons.Infinity,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.75f),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column {
            Text(
                text = stringResource(Res.string.autoplay),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
            Text(
                text = stringResource(
                    if (hasTracks) Res.string.autoplay_queue_description else Res.string.autoplay_empty_description,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.55f),
            )
        }
    }
}

/**
 * How far in from either end of the queue a held row starts scrolling the list,
 * and how fast it scrolls once it is all the way at the edge.
 *
 * The zone is a shade deeper than the 28.dp the list fades out over, so the
 * list is already moving by the time the row begins to disappear into the fade
 * rather than only once it has. The speed at the edge is about six rows a
 * second: quick enough to cross a long queue without waiting on it, slow
 * enough to still read the titles going past and stop on the right one.
 */
private val QUEUE_EDGE_SCROLL_ZONE = 40.dp
private val QUEUE_EDGE_SCROLL_SPEED = 340.dp

/**
 * The pace, in pixels a second, to scroll a list at while a row occupying
 * [top] to [bottom] is held in a viewport spanning [viewportStart] to
 * [viewportEnd] — negative towards the start of the list, positive towards its
 * end, and zero while the row is clear of both edges.
 *
 * Ramped by how far into the [zone] the row has reached, so how fast the queue
 * goes by stays the user's to choose — but from a fifth of [speed] rather than
 * from nothing, since a row just inside the zone should visibly move the list
 * instead of creeping a pixel a second until it is pushed further. A viewport
 * too short to hold the row clear of both edges at once scrolls neither way,
 * rather than picking one arbitrarily and running away with it.
 */
fun edgeScrollSpeed(
    top: Float,
    bottom: Float,
    viewportStart: Int,
    viewportEnd: Int,
    zone: Float,
    speed: Float,
): Float {
    if (zone <= 0f) return 0f
    val intoStart = (viewportStart + zone) - top
    val intoEnd = bottom - (viewportEnd - zone)
    val reach = when {
        intoStart > 0f && intoEnd <= 0f -> -intoStart
        intoEnd > 0f && intoStart <= 0f -> intoEnd
        else -> return 0f
    }
    val ramp = speed * (0.2f + 0.8f * (abs(reach) / zone).coerceAtMost(1f))
    return if (reach < 0f) -ramp else ramp
}

@Composable
private fun rememberQueueDrag(
    listState: LazyListState,
    tracks: QueueTracks,
    onMove: (Int, Int) -> Unit,
    onActiveChange: (Boolean) -> Unit,
): QueueDrag {
    val drag = remember(listState) { QueueDrag(listState) }
    drag.tracks = tracks
    drag.onMove = onMove
    drag.onActiveChange = onActiveChange
    with(LocalDensity.current) {
        drag.edgeZone = QUEUE_EDGE_SCROLL_ZONE.toPx()
        drag.edgeSpeed = QUEUE_EDGE_SCROLL_SPEED.toPx()
    }
    // Held near either edge, the row scrolls the list under itself. The finger
    // stays put, so each frame's scroll is settled as if the list had moved and
    // the row hadn't — it swaps through the rows going past on the same terms.
    val direction = drag.autoScrollDir
    LaunchedEffect(drag, direction) {
        if (direction == 0) return@LaunchedEffect
        listState.scroll {
            var previous = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                // A dropped frame paid back in full lands as a lurch, so it isn't.
                val seconds = ((now - previous) / 1_000_000_000f).coerceAtMost(1f / 30f)
                previous = now
                // Nowhere left to scroll: let go of the list rather than spin.
                if (scrollBy(drag.autoScrollSpeed * seconds) == 0f) break
                drag.scrolled()
            }
        }
    }
    return drag
}

/**
 * The one drag [InlineQueue] can have at a time.
 *
 * Everything turns on [heldCenter], where the finger holds the row's centre in
 * the list's viewport. Only the finger moves it. Swaps are read off the live
 * layout against it, each sent to the player the moment the row crosses a
 * neighbour, and the row itself is drawn at [heldTop] by an overlay — never
 * from its own slot, which jumps a whole row the frame a swap lands.
 */
private class QueueDrag(private val listState: LazyListState) {
    var tracks = QueueTracks.EMPTY
    var onMove: (Int, Int) -> Unit = { _, _ -> }

    /** See [PartySync.beginQueueDrag]: a jam hears about the reorder once, on drop. */
    var onActiveChange: (Boolean) -> Unit = {}

    /** [QUEUE_EDGE_SCROLL_ZONE] and [QUEUE_EDGE_SCROLL_SPEED], in pixels. */
    var edgeZone = 0f
    var edgeSpeed = 0f

    /** The row being moved; null at rest. */
    var held by mutableStateOf<QueueTrack?>(null)
        private set

    /** Where the held row is drawn: its top in the viewport, kept on screen. */
    var heldTop by mutableFloatStateOf(0f)
        private set

    /** -1, 0 or 1 — state, because it starts and stops the scroll loop. */
    var autoScrollDir by mutableIntStateOf(0)
        private set

    /** Signed, px a second. Not state: only the loop reads it, once a frame. */
    var autoScrollSpeed = 0f
        private set

    private var section = QueueSection.USER
    private var heldCenter = 0f
    private var heldSize = 0

    /** Where the last swap sent will put the row, until the list shows it there. */
    private var awaiting: Int? = null

    fun start(key: String, section: QueueSection) {
        val track = tracks[section].firstOrNull { it.key == key } ?: return
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        this.section = section
        heldSize = item.size
        heldCenter = item.offset + item.size / 2f
        heldTop = item.offset.toFloat()
        awaiting = null
        held = track
        onActiveChange(true)
    }

    fun drag(deltaY: Float) = settle(deltaY)

    fun scrolled() = settle(0f)

    fun end(key: String) {
        if (held?.key != key) return
        held = null
        awaiting = null
        setAutoScroll(0f)
        onActiveChange(false)
    }

    private fun settle(deltaY: Float) {
        val key = held?.key ?: return
        val rows = tracks[section]
        val info = listState.layoutInfo
        val items = info.visibleItemsInfo
        val half = heldSize / 2f

        // Stopped at the ends of its own section where those are on screen,
        // rather than running on past them into rows it can't trade with.
        var center = heldCenter + deltaY
        rows.firstOrNull()?.let { first ->
            items.firstOrNull { it.key == first.key }?.let { center = center.coerceAtLeast(it.offset + half) }
        }
        rows.lastOrNull()?.let { last ->
            items.firstOrNull { it.key == last.key }?.let { center = center.coerceAtMost(it.offset + it.size - half) }
        }
        heldCenter = center
        val top = center - half
        val minTop = info.viewportStartOffset.toFloat()
        heldTop = top.coerceIn(minTop, (info.viewportEndOffset - heldSize).toFloat().coerceAtLeast(minTop))

        // Its slot is out of view: nothing to swap against until the list brings it back.
        val dragged = items.firstOrNull { it.key == key } ?: return setAutoScroll(0f)
        aimAutoScroll(top, key, rows)

        // A swap already sent but not laid out yet — deciding another off the
        // old layout would send the same one twice.
        awaiting?.let {
            if (dragged.index != it) return
            awaiting = null
        }
        val target = items
            .filter { item -> item.key != key && rows.any { it.key == item.key } }
            .minByOrNull { abs(it.offset + it.size / 2f - center) }
            ?: return
        // Half a row of overlap per swap, so a row isn't traded back and forth
        // over a single pixel of travel.
        if (abs(center - (target.offset + target.size / 2f)) > target.size / 2f) return
        // LazyColumn keeps its place by the key of its first visible row; move
        // that row while there's list above it and the whole list follows it
        // along by a row. Waiting a few frames for the scroll to bring in the
        // next row up avoids it.
        if (target.index == listState.firstVisibleItemIndex && listState.canScrollBackward) return
        val from = rows.firstOrNull { it.key == key }?.timelineIndex ?: return
        val to = rows.firstOrNull { it.key == target.key }?.timelineIndex ?: return
        onMove(from, to)
        awaiting = target.index
    }

    /** Only while there's a row that way to trade with, and list left to scroll. */
    private fun aimAutoScroll(top: Float, key: String, rows: List<QueueTrack>) {
        val info = listState.layoutInfo
        val speed = edgeScrollSpeed(
            top = top,
            bottom = top + heldSize,
            viewportStart = info.viewportStartOffset,
            viewportEnd = info.viewportEndOffset,
            zone = edgeZone,
            speed = edgeSpeed,
        )
        val blocked = when {
            speed < 0f -> rows.firstOrNull()?.key == key || !listState.canScrollBackward
            speed > 0f -> rows.lastOrNull()?.key == key || !listState.canScrollForward
            else -> true
        }
        setAutoScroll(if (blocked) 0f else speed)
    }

    private fun setAutoScroll(speed: Float) {
        autoScrollSpeed = speed
        val direction = when {
            speed > 0f -> 1
            speed < 0f -> -1
            else -> 0
        }
        if (autoScrollDir != direction) autoScrollDir = direction
    }
}

@Composable
private fun InlineQueueRow(
    song: Song,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    /** @see InlineQueue */
    locked: Boolean = false,
    /**
     * Swiping the row to the right files its song in a playlist; null leaves
     * that swipe out. The queue lock doesn't hold it back, because adding a
     * song to a playlist leaves the queue as it is.
     */
    onAddToPlaylist: (() -> Unit)? = null,
    /**
     * Null outside Select. Inside it, whether this row is picked: the row then
     * shows a tick in place of its remove button, and neither swipes nor drags.
     */
    selected: Boolean? = null,
    /** Shows the handle; drags on it go to the callbacks below. */
    draggable: Boolean = false,
    /** The copy drawn under the finger while the row is being moved. */
    lifted: Boolean = false,
    onDragStart: () -> Unit = {},
    onDrag: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
) {
    val swipeOffset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 72.dp.toPx() }
    val addReachPx = with(density) { 120.dp.toPx() }
    // The swipe and handle detectors below start once and keep running across
    // recompositions, so they read the row's callbacks through these. A song
    // added, moved or taken out above this row changes its timeline index, and
    // a swipe still holding the index from the row's first composition took
    // out whichever song had come to sit there. Adapted from Auris
    // (https://github.com/OreoMuncher45/Auris, GNU GPL v3).
    val currentOnRemove by rememberUpdatedState(onRemove)
    val currentOnAddToPlaylist by rememberUpdatedState(onAddToPlaylist)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val settle: () -> Unit = {
        scope.launch {
            swipeOffset.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow))
        }
    }

    // Left takes the row out of the queue; right files its song in a playlist.
    // Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
    val canRemove = !isCurrent && !locked && !lifted && selected == null
    val canAdd = !isCurrent && !lifted && selected == null && onAddToPlaylist != null
    val swipeGesture = if (canRemove || canAdd) {
        Modifier.pointerInput(canRemove, canAdd) {
            var swiping = false
            try {
                detectHorizontalDragGestures(
                    onDragStart = { swiping = true },
                    onDragEnd = {
                        swiping = false
                        when (queueSwipeOutcome(swipeOffset.value, dismissThresholdPx, canRemove, canAdd)) {
                            QueueSwipe.REMOVE -> scope.launch {
                                haptics.play(Haptic.Tap)
                                swipeOffset.animateTo(-1200f, tween(durationMillis = 180, easing = FastOutSlowInEasing))
                                currentOnRemove()
                            }
                            QueueSwipe.ADD_TO_PLAYLIST -> {
                                haptics.play(Haptic.Tap)
                                // The song stays in the queue, so its row comes back.
                                settle()
                                currentOnAddToPlaylist?.invoke()
                            }
                            QueueSwipe.SETTLE -> settle()
                        }
                    },
                    onDragCancel = {
                        swiping = false
                        settle()
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        val newOffset = queueSwipeOffset(swipeOffset.value, dragAmount, canRemove, canAdd, addReachPx)
                        if (newOffset != swipeOffset.value) {
                            change.consume()
                            scope.launch { swipeOffset.snapTo(newOffset) }
                        }
                    }
                )
            } finally {
                // Locked or put into Select with a finger still on it, the row
                // loses this detector mid-swipe and neither end runs; it slides
                // back rather than staying half swiped.
                if (swiping) settle()
            }
        }
    } else Modifier

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp)),
    ) {
        if (swipeOffset.value > 0f) {
            val addAlpha = (swipeOffset.value / dismissThresholdPx).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(Color(0xFF43A047).copy(alpha = addAlpha * 0.9f))
                    .padding(start = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.PlaylistAdd,
                    contentDescription = stringResource(Res.string.queue_swipe_add_to_playlist),
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (!isCurrent && !locked && swipeOffset.value < 0f) {
            val deleteAlpha = (-swipeOffset.value / dismissThresholdPx).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(Color(0xFFE53935).copy(alpha = deleteAlpha * 0.9f))
                    .padding(end = 16.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.remove_from_queue),
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(swipeOffset.value.roundToInt(), 0) }
                .then(swipeGesture)
                .clip(RoundedCornerShape(8.dp))
                .background(if (lifted) Color.White.copy(alpha = 0.06f) else Color.Transparent)
                // Disabled rather than ignored: a tap that ripples and then does
                // nothing reads as the app having missed it.
                .clickable(enabled = !locked, onClick = onClick)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        if (draggable) {
            Icon(
                Icons.Rounded.DragHandle,
                contentDescription = stringResource(Res.string.drag_to_reorder),
                tint = Color.White.copy(alpha = 0.4f),
                modifier = Modifier
                    .size(20.dp)
                    // The glyph sits well inset in its own box; this pulls it
                    // back to the row's edge.
                    .offset(x = (-4).dp)
                    .pointerInput(Unit) {
                        var dragging = false
                        try {
                            detectDragGestures(
                                onDragStart = {
                                    dragging = true
                                    currentOnDragStart()
                                },
                                onDragEnd = {
                                    dragging = false
                                    currentOnDragEnd()
                                },
                                onDragCancel = {
                                    dragging = false
                                    currentOnDragEnd()
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    currentOnDrag(amount.y)
                                },
                            )
                        } finally {
                            // The handle leaves with the finger still on it when
                            // the queue locks or Select starts; neither end runs
                            // then, and the lifted copy would stay over the list.
                            if (dragging) currentOnDragEnd()
                        }
                    },
            )
            Spacer(Modifier.width(4.dp))
        }
        AsyncImage(
            model = rememberRemoteArtworkUrl(song),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .trackArtSize(44.dp, song.isVideo)
                .clip(RoundedCornerShape(6.dp))
                .thumbnailBorder(RoundedCornerShape(6.dp))
                .background(Color.White.copy(alpha = 0.08f)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            ExplicitSongTitle(
                song = song,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) Color.White else Color.White.copy(alpha = 0.92f),
            )
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isCurrent) {
            Icon(
                Icons.Rounded.GraphicEq,
                contentDescription = stringResource(Res.string.now_playing),
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
        }
        if (selected != null) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = if (selected) stringResource(Res.string.selected) else null,
                    tint = Color.White.copy(alpha = if (selected) 1f else 0.55f),
                    modifier = Modifier.size(22.dp),
                )
            }
        } else if (!locked) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.remove_from_queue),
                    tint = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
    }
}

/**
 * How long the shuffle pill ignores further taps after one lands.
 *
 * Toggling shuffle replaces the upcoming stretch of the live queue. A second
 * tap while that command is crossing the session boundary could otherwise ask
 * to undo work that has not landed yet. One tap is all a toggle can usefully
 * mean in that window, so the rest are dropped rather than queued behind it.
 */
private const val SHUFFLE_TAP_WINDOW_MS = 400L
/**
 * The same gate for AutoPlay, held longer because its work is heavier: the
 * toggle crosses to the playback service, tears down the in-flight suggestion
 * load, and then either strips AutoPlay's tracks out of the queue or goes back
 * to the network for a fresh set of them.
 */
private const val AUTOPLAY_TAP_WINDOW_MS = 700L

/**
 * One tap per [windowMs]: true for a tap to act on, false for one that lands
 * inside the window of the last and is dropped.
 */
@Composable
private fun rememberTapWindow(windowMs: Long): () -> Boolean {
    val lastTap = remember { mutableLongStateOf(-windowMs) }
    return {
        val now = uptimeMillis()
        (now - lastTap.longValue >= windowMs).also { if (it) lastTap.longValue = now }
    }
}

/**
 * The pills along the top of the queue: shuffle, repeat and AutoPlay (how the
 * queue plays, in Apple Music's order), then the sleep timer and the reorder
 * lock. The player's one home for the three playback modes, so the row under
 * the transport keeps its output button while the queue is up.
 */
@Composable
internal fun QueueStadiumControls(
    shuffleEnabled: Boolean,
    onToggleShuffle: (() -> Unit)?,
    repeatMode: Int,
    onCycleRepeat: (() -> Unit)?,
    autoplayEnabled: Boolean,
    onToggleAutoplay: (() -> Unit)?,
    onOpenSleepTimer: (() -> Unit)?,
    reorderLocked: Boolean,
    onToggleReorderLock: () -> Unit,
    controlsLocked: Boolean,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    val shuffleTap = rememberTapWindow(SHUFFLE_TAP_WINDOW_MS)
    val autoplayTap = rememberTapWindow(AUTOPLAY_TAP_WINDOW_MS)
    val ink = LocalPlayerInk.current
    val pillShape = RoundedCornerShape(percent = 50)
    val activeBg = ink.copy(alpha = 0.88f)
    val activeTint = Color.Black
    val inactiveBg = ink.copy(alpha = 0.12f)
    val inactiveTint = ink

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shuffleBg by animateColorAsState(if (shuffleEnabled) activeBg else inactiveBg, label = "queueShuffleBg")
        val shuffleContent by animateColorAsState(if (shuffleEnabled) activeTint else inactiveTint, label = "queueShuffleTint")
        Box(
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .clip(pillShape)
                .background(shuffleBg)
                .clickable(enabled = onToggleShuffle != null && !controlsLocked) {
                    if (shuffleTap()) {
                        haptics.play(Haptic.Select)
                        onToggleShuffle?.invoke()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = BitChordIcons.PlayerShuffle,
                contentDescription = stringResource(if (shuffleEnabled) Res.string.shuffle_on else Res.string.shuffle_off),
                tint = shuffleContent,
                modifier = Modifier.size(19.dp),
            )
        }

        val isRepeatActive = repeatMode != 0
        val repeatBg by animateColorAsState(if (isRepeatActive) activeBg else inactiveBg, label = "queueRepeatBg")
        val repeatContent by animateColorAsState(if (isRepeatActive) activeTint else inactiveTint, label = "queueRepeatTint")
        Box(
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .clip(pillShape)
                .background(repeatBg)
                .clickable(enabled = onCycleRepeat != null && !controlsLocked) {
                    haptics.play(Haptic.Select)
                    onCycleRepeat?.invoke()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (repeatMode == 1) BitChordIcons.RepeatOne else BitChordIcons.PlayerRepeat,
                contentDescription = when (repeatMode) {
                    RepeatModes.ONE -> stringResource(Res.string.repeat_one)
                    RepeatModes.ALL -> stringResource(Res.string.repeat_all)
                    else -> stringResource(Res.string.repeat_off)
                },
                tint = repeatContent,
                modifier = Modifier.size(19.dp),
            )
        }

        val autoplayBg by animateColorAsState(if (autoplayEnabled) activeBg else inactiveBg, label = "queueAutoplayBg")
        val autoplayContent by animateColorAsState(if (autoplayEnabled) activeTint else inactiveTint, label = "queueAutoplayTint")
        Box(
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .clip(pillShape)
                .background(autoplayBg)
                .clickable(enabled = onToggleAutoplay != null && !controlsLocked) {
                    if (autoplayTap()) {
                        haptics.play(Haptic.Select)
                        onToggleAutoplay?.invoke()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = BitChordIcons.PlayerAutoplay,
                contentDescription = stringResource(if (autoplayEnabled) Res.string.autoplay_on else Res.string.autoplay_off),
                tint = autoplayContent,
                modifier = Modifier.size(19.dp),
            )
        }

        val timerBg by animateColorAsState(inactiveBg, label = "queueTimerBg")
        val timerContent by animateColorAsState(inactiveTint, label = "queueTimerTint")
        Box(
            modifier = Modifier
                .weight(1.1f)
                .height(38.dp)
                // The timer's panel hangs off this pill, not the ⋯.
                .menuAnchor()
                .clip(pillShape)
                .background(timerBg)
                .clickable(enabled = onOpenSleepTimer != null) {
                    haptics.play(Haptic.Select)
                    onOpenSleepTimer?.invoke()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = BitChordIcons.Clock,
                contentDescription = stringResource(Res.string.sleep_timer),
                tint = timerContent,
                modifier = Modifier.size(17.dp),
            )
        }

        val lockBg by animateColorAsState(if (!reorderLocked) activeBg else inactiveBg, label = "queueLockBg")
        val lockContent by animateColorAsState(if (!reorderLocked) activeTint else inactiveTint, label = "queueLockTint")
        Box(
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .clip(pillShape)
                .background(lockBg)
                .clickable(enabled = !controlsLocked) {
                    haptics.play(Haptic.Select)
                    onToggleReorderLock()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (reorderLocked) BitChordIcons.Lock else BitChordIcons.LockOpen,
                contentDescription = if (reorderLocked) "Locked" else "Unlocked",
                tint = lockContent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/*
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris),
 * app/src/main/java/com/music/bitchord/ui/screens/FlowScreen.kt.
 * GNU GPL v3, like this project.
 */
package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.flow.FLOW_TUNER_GENRES
import com.music.bitchord.data.flow.FlowMood
import com.music.bitchord.data.flow.FlowRules
import com.music.bitchord.data.flow.FlowStatus
import com.music.bitchord.data.flow.FlowStore
import com.music.bitchord.data.flow.FlowTuner
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.playingRowMatcher
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.playback.PlayerState
import com.music.bitchord.playback.QueueSource
import com.music.bitchord.sharedui.resources.Res as SharedRes
import com.music.bitchord.sharedui.resources.mood_chill
import com.music.bitchord.sharedui.resources.mood_feeling_blue
import com.music.bitchord.sharedui.resources.mood_fitness
import com.music.bitchord.sharedui.resources.mood_focus
import com.music.bitchord.sharedui.resources.mood_love
import com.music.bitchord.sharedui.resources.mood_party
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.ROW_DIVIDER_INSET
import com.music.bitchord.ui.components.SongRow
import com.music.bitchord.ui.components.songListSkeleton
import com.music.bitchord.ui.components.stableRowKeys
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import org.jetbrains.compose.resources.stringResource as sharedString

/**
 * The Flow page as a route draws it: reads the mix and its settings, and
 * wires the page's taps to the view model and the player.
 *
 * [onPlay] starts the mix the way a station starts — see
 * [com.music.bitchord.playback.QueueController.startFlow] — and is passed
 * whether to shuffle it.
 */
@Composable
fun FlowPage(
    viewModel: MainViewModel,
    player: PlayerState,
    onPlay: (shuffled: Boolean) -> Unit,
    playFrom: (List<Song>, Int, QueueSource) -> Unit,
    openSongMenu: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    contentPadding: PaddingValues,
) {
    val tracks by viewModel.flowQueue.collectAsStateWithLifecycle()
    val status by viewModel.flowStatus.collectAsStateWithLifecycle()
    val loading by viewModel.flowLoading.collectAsStateWithLifecycle()
    val saved by viewModel.flowSaved.collectAsStateWithLifecycle()
    val likeStatuses by viewModel.likeStatuses.collectAsStateWithLifecycle()
    val mood by FlowStore.mood.collectAsStateWithLifecycle()
    val tuner by FlowStore.tuner.collectAsStateWithLifecycle()
    val banned by FlowStore.banned.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var saving by rememberSaveable { mutableStateOf(false) }
    // Opening the page only shows the mix. A first visit, or one after the
    // kept mix went stale, is the one time it builds by itself; and again the
    // moment Flow opens, for a page visited while the library was loading.
    LaunchedEffect(status.unlocked) { viewModel.onFlowShown() }
    // Endless: reading down to the last few rows grows the list, once per
    // arrival there, so a radio that has nothing more isn't asked again on
    // every frame of a fling.
    val trackCount = (tracks as? UiState.Success)?.data?.size ?: 0
    LaunchedEffect(listState, trackCount) {
        if (trackCount == 0) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            layout.totalItemsCount > 0 && last >= layout.totalItemsCount - 4
        }.distinctUntilChanged().filter { it }.collect { viewModel.growFlow() }
    }
    val current = player.song
    // The heart likes what is playing only while that is one of Flow's own.
    val currentFromFlow = current?.playbackSourceId == FlowRules.FLOW_BROWSE_ID
    FlowScreen(
        tracksState = tracks,
        mood = mood,
        tuner = tuner,
        status = status,
        banned = banned,
        isSaved = saved,
        rebuilding = loading,
        genresAvailable = ArtistFacts.genresAvailable,
        listState = listState,
        onPlay = { onPlay(false) },
        onShuffle = { onPlay(true) },
        onNewMix = viewModel::newFlowMix,
        currentLiked = if (currentFromFlow) likeStatuses[current?.videoId] == LikeStatus.LIKE else null,
        onToggleLike = { current?.let { viewModel.toggleLike(it.videoId) } },
        onSave = { saving = true },
        onApply = viewModel::applyFlowConfig,
        onBan = viewModel::banFromFlow,
        onUnban = viewModel::unbanFromFlow,
        onSongClick = { songs, index ->
            playFrom(songs, index, QueueSource(FlowRules.FLOW_RADIO_NAME, PlaybackSourceType.HOME, FlowRules.FLOW_BROWSE_ID))
            // Near the end of the list: grow it before the reader gets there.
            if (index >= songs.size - 5) viewModel.growFlow()
        },
        onSongLongPress = openSongMenu,
        onSongSwipe = onSongSwipe,
        onRetry = viewModel::newFlowMix,
        contentPadding = contentPadding,
        currentSong = current,
        isPlaying = player.isPlaying,
    )
    if (saving) {
        val defaultName = stringResource(R.string.flow_save_default_name)
        val moodName = moodLabel(mood)
        FlowSaveDialog(
            initial = if (mood == FlowMood.FLOW) defaultName else "$defaultName · $moodName",
            onDismiss = { saving = false },
            onConfirm = { name ->
                saving = false
                viewModel.saveFlow(name)
            },
        )
    }
}

/**
 * Flow: a header with Play, Shuffle and the Tuner, the moods as a strip of
 * chips, the Tuner card when it is open, then the mix itself.
 *
 * Tuner edits are drafts until Apply: the mood, both sliders and the genre
 * chips only change what is on screen, and one tap commits them with a single
 * rebuild, so dragging a slider never reshuffles the mix under the thumb.
 *
 * [currentLiked] is null when what is playing is not from Flow, and the heart
 * is left off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowScreen(
    tracksState: UiState<List<Song>>,
    mood: FlowMood,
    tuner: FlowTuner,
    status: FlowStatus,
    banned: List<Song>,
    isSaved: Boolean,
    rebuilding: Boolean,
    genresAvailable: Boolean,
    listState: LazyListState,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onNewMix: () -> Unit,
    currentLiked: Boolean?,
    onToggleLike: () -> Unit,
    onSave: () -> Unit,
    onApply: (FlowMood, Float, Float, Set<String>) -> Unit,
    onBan: (Song) -> Unit,
    onUnban: (String) -> Unit,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    onRetry: () -> Unit,
    contentPadding: PaddingValues,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    modifier: Modifier = Modifier,
) {
    // Drafts start again whenever what they draft changes, which is after Apply.
    var draftMood by remember(mood) { mutableStateOf(mood) }
    var draftDiscovery by remember(tuner.discovery) { mutableFloatStateOf(tuner.discovery) }
    var draftMemory by remember(tuner.memory) { mutableFloatStateOf(tuner.memory) }
    var draftExcluded by remember(tuner.excludedGenres) { mutableStateOf(tuner.excludedGenres) }
    var showTuner by rememberSaveable { mutableStateOf(false) }
    val dirty = draftMood != mood || draftDiscovery != tuner.discovery ||
        draftMemory != tuner.memory || draftExcluded != tuner.excludedGenres
    val songs = (tracksState as? UiState.Success)?.data.orEmpty()
    val apply = { onApply(draftMood, draftDiscovery, draftMemory, draftExcluded) }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item(key = "flow:hero") {
            FlowHero(
                mood = mood,
                trackCount = songs.size,
                isSaved = isSaved,
                rebuilding = rebuilding,
                tunerDirty = dirty,
                tunerOpen = showTuner,
                currentLiked = currentLiked,
                canPlay = songs.isNotEmpty() || status.unlocked,
                onPlay = onPlay,
                onShuffle = onShuffle,
                onSave = onSave,
                onToggleLike = onToggleLike,
                onTune = { showTuner = !showTuner },
            )
        }
        item(key = "flow:moods") {
            FlowMoodStrip(
                mood = draftMood,
                onMood = { picked ->
                    draftMood = picked
                    // With the Tuner shut there is no Apply to reach, so a
                    // mood picked from the strip alone rebuilds at once.
                    if (!showTuner && picked != mood) {
                        onApply(picked, tuner.discovery, tuner.memory, tuner.excludedGenres)
                    }
                },
            )
        }
        if (showTuner) {
            item(key = "flow:tuner") {
                FlowTunerCard(
                    tuner = tuner.copy(
                        discovery = draftDiscovery,
                        memory = draftMemory,
                        excludedGenres = draftExcluded,
                    ),
                    genresAvailable = genresAvailable,
                    onDiscovery = { draftDiscovery = it },
                    onMemory = { draftMemory = it },
                    onToggleGenre = { genre, enabled ->
                        draftExcluded = if (enabled) draftExcluded - genre.lowercase()
                        else draftExcluded + genre.lowercase()
                    },
                    dirty = dirty,
                    rebuilding = rebuilding,
                    onApply = apply,
                )
            }
        }
        if (songs.isNotEmpty()) {
            item(key = "flow:tracks-header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = PAGE_GUTTER, end = PAGE_GUTTER - 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.songs),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onNewMix, enabled = !rebuilding) {
                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.flow_new_mix))
                    }
                }
            }
        }
        when (tracksState) {
            is UiState.Loading -> songListSkeleton(count = 8, keyPrefix = "skeleton:flow")
            is UiState.Error -> item(key = "flow:message") {
                MessageState(
                    message = tracksState.message,
                    actionLabel = stringResource(R.string.try_again),
                    onAction = onRetry,
                )
            }
            is UiState.Success -> {
                if (songs.isEmpty()) {
                    if (!status.unlocked) {
                        item(key = "flow:locked") { FlowLockedCard(status = status) }
                    }
                } else {
                    val isCurrentRow = playingRowMatcher(songs, currentSong)
                    val keys = stableRowKeys(songs.map { it.videoId })
                    items(count = songs.size, key = { "flow:${keys[it]}" }) { index ->
                        val song = songs[index]
                        Column {
                            SongRow(
                                song = song,
                                onClick = { onSongClick(songs, index) },
                                onLongPress = { onSongLongPress(song) },
                                onSwipeToQueue = { onSongSwipe(song) },
                                isCurrent = isCurrentRow(song),
                                isPlaying = isCurrentRow(song) && isPlaying,
                                searchPlayingStyle = true,
                                trailing = {
                                    IconButton(onClick = { onBan(song) }) {
                                        Icon(
                                            Icons.Rounded.Block,
                                            contentDescription = stringResource(R.string.flow_ban),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                },
                            )
                            if (index < songs.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (banned.isNotEmpty()) {
            item(key = "flow:banned") {
                FlowBans(banned = banned, onUnban = onUnban)
            }
        }
        item(key = "flow:spacer") { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * The header. The page's title is the top bar's, so this starts with what the
 * mix is: the mood, how many tracks, whether it is saved, then the buttons.
 */
@Composable
private fun FlowHero(
    mood: FlowMood,
    trackCount: Int,
    isSaved: Boolean,
    rebuilding: Boolean,
    tunerDirty: Boolean,
    tunerOpen: Boolean,
    currentLiked: Boolean?,
    canPlay: Boolean,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onSave: () -> Unit,
    onToggleLike: () -> Unit,
    onTune: () -> Unit,
) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = PAGE_GUTTER),
        ) {
            Icon(Icons.Rounded.AllInclusive, null, tint = dim, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (mood == FlowMood.FLOW) {
                    stringResource(R.string.flow_subtitle)
                } else {
                    moodLabel(mood) + " · " + stringResource(R.string.flow_subtitle)
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = PAGE_GUTTER),
        ) {
            if (trackCount > 0) {
                Text(
                    text = stringResource(
                        if (isSaved) R.string.flow_meta_saved else R.string.flow_meta_growing,
                        trackCount,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = dim,
                )
            }
            if (rebuilding) {
                CircularProgressIndicator(
                    Modifier.size(12.dp),
                    strokeWidth = 1.5.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onPlay,
                enabled = canPlay,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(R.string.play),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            FlowCircleButton(
                icon = Icons.Rounded.Shuffle,
                description = stringResource(R.string.shuffle),
                onClick = onShuffle,
                enabled = canPlay,
            )
            if (currentLiked != null) {
                FlowCircleButton(
                    icon = if (currentLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    description = stringResource(R.string.like),
                    onClick = onToggleLike,
                    filled = currentLiked,
                )
            }
            Box(contentAlignment = Alignment.TopEnd) {
                FlowCircleButton(
                    icon = Icons.Rounded.Tune,
                    description = stringResource(R.string.flow_tuner),
                    onClick = onTune,
                    selected = tunerOpen,
                )
                if (tunerDirty) {
                    Box(
                        Modifier
                            .padding(top = 2.dp, end = 2.dp)
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape),
                    )
                }
            }
        }
        if (!isSaved && trackCount > 0) {
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = onSave, modifier = Modifier.padding(horizontal = PAGE_GUTTER - 12.dp)) {
                Text(stringResource(R.string.flow_save))
            }
        }
    }
}

/** A round tonal button: surface wash, hairline rim, theme glyph; a red heart when loved. */
@Composable
private fun FlowCircleButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    selected: Boolean = false,
    filled: Boolean = false,
    size: Dp = 50.dp,
) {
    val glyph = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
            )
            .border(0.5.dp, glyph.copy(alpha = 0.3f), CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, description,
            tint = if (filled) Color(0xFFFF5B6E) else glyph.copy(alpha = if (enabled) 1f else 0.4f),
            modifier = Modifier.size(22.dp),
        )
    }
}

/** A mood's name: Find Your Mood's own, so the two read alike. The whole mix is just Flow. */
@Composable
internal fun moodLabel(mood: FlowMood): String = when (mood) {
    FlowMood.FLOW -> stringResource(R.string.flow)
    FlowMood.LOVE -> sharedString(SharedRes.string.mood_love)
    FlowMood.WORKOUT -> sharedString(SharedRes.string.mood_fitness)
    FlowMood.CHILL -> sharedString(SharedRes.string.mood_chill)
    FlowMood.SAD -> sharedString(SharedRes.string.mood_feeling_blue)
    FlowMood.FOCUS -> sharedString(SharedRes.string.mood_focus)
    FlowMood.PARTY -> sharedString(SharedRes.string.mood_party)
}

/** The moods as one strip of chips: a swipe, not a page. */
@Composable
private fun FlowMoodStrip(
    mood: FlowMood,
    onMood: (FlowMood) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp)) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
        ) {
            items(FlowMood.entries.toList()) { m ->
                FilterChip(
                    selected = m == mood,
                    onClick = { onMood(m) },
                    label = { Text(moodLabel(m)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowTunerCard(
    tuner: FlowTuner,
    genresAvailable: Boolean,
    onDiscovery: (Float) -> Unit,
    onMemory: (Float) -> Unit,
    onToggleGenre: (String, Boolean) -> Unit,
    dirty: Boolean,
    rebuilding: Boolean,
    onApply: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                stringResource(R.string.flow_tuner),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            SliderEnds(stringResource(R.string.flow_personal), stringResource(R.string.flow_adventurous))
            Slider(value = tuner.discovery, onValueChange = onDiscovery, modifier = Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.flow_discovery_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            SliderEnds(stringResource(R.string.flow_alltime), stringResource(R.string.flow_recent))
            Slider(value = tuner.memory, onValueChange = onMemory, modifier = Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.flow_memory_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Genres come from artist tags, which only exist when the genre
            // lookups behind Replay are on. Without them the switches would
            // change nothing, so they are not offered.
            if (genresAvailable) {
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.flow_genres),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FLOW_TUNER_GENRES.forEach { genre ->
                        FilterChip(
                            selected = tuner.isGenreEnabled(genre),
                            onClick = { onToggleGenre(genre, !tuner.isGenreEnabled(genre)) },
                            label = { Text(genre) },
                        )
                    }
                }
            }
            if (dirty) {
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onApply,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !rebuilding,
                ) {
                    if (rebuilding) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.flow_apply))
                }
            }
        }
    }
}

@Composable
private fun SliderEnds(start: String, end: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(start, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(end, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun FlowLockedCard(status: FlowStatus) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.AllInclusive, null, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.flow_locked_title, FlowRules.UNLOCK_FAV_TOTAL),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.flow_locked_subtitle, status.neededMore),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** What has been taken out of Flow, by name, each with a way back in. */
@Composable
private fun FlowBans(
    banned: List<Song>,
    onUnban: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Block, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(R.string.flow_banned),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(8.dp))
            banned.take(20).forEach { song ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = listOf(song.title, song.artist).filter { it.isNotBlank() }.joinToString(" · ")
                            .ifBlank { song.videoId },
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    AssistChip(onClick = { onUnban(song.videoId) }, label = { Text(stringResource(R.string.remove)) })
                }
            }
        }
    }
}

/** Asks what to call the mix before it is saved as a playlist. */
@Composable
fun FlowSaveDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.flow_save)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.playlist_name)) },
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim()) },
                enabled = name.isNotBlank(),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.model.PlaylistTag
import com.music.bitchord.data.model.PlaylistTags
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.icons.SfIcons
import kotlin.math.roundToInt

/**
 * What the tags sheet is open on: one playlist, to give it tags and take them
 * away, or none, to name, order and delete the tags themselves.
 */
data class PlaylistTagsTarget(val playlistId: String? = null, val playlistTitle: String? = null)

/**
 * The playlists' tags. (As in ArchiveTune, github.com/rukamori/ArchiveTune,
 * GPL-3.0.)
 *
 * On a playlist, from its menu, each tag is a row to tick or untick. On none,
 * from the tile beside the Library's tag chips, a row's name is tapped to
 * rename it, its handle dragged to move it, and its bin tapped twice to delete
 * it, the second time to confirm, as a playlist's Delete asks. Both open on
 * the field that makes a tag; on a playlist the new tag goes straight on it.
 *
 * Each change is kept as it is made, so there is nothing to confirm and
 * nothing to lose by closing the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistTagsSheet(target: PlaylistTagsTarget, onDismiss: () -> Unit) {
    val tags by AppSettings.playlistTags.collectAsStateWithLifecycle()
    val playlistId = target.playlistId
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 22.dp, end = 10.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.playlist_tags),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = target.playlistTitle ?: stringResource(R.string.playlist_tags_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.done),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

            NewTagField(
                // On a playlist a name that is taken means that tag, which
                // [PlaylistTags.added] puts on it; only the list of tags itself
                // has nothing to do with a second one.
                isTaken = { name -> playlistId == null && tags.named(name) != null },
                onAdd = { name -> AppSettings.updatePlaylistTags { it.added(name, playlistId) } },
                // Nothing else to do on a sheet with no tags yet.
                focusOnOpen = tags.tags.isEmpty(),
            )

            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) {
                when {
                    tags.tags.isEmpty() -> Text(
                        text = stringResource(R.string.playlist_tags_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 14.dp),
                    )

                    playlistId != null -> tags.tags.forEach { tag ->
                        TagTickRow(
                            tag = tag,
                            ticked = tags.has(playlistId, tag.id),
                            onClick = { AppSettings.updatePlaylistTags { it.toggled(playlistId, tag.id) } },
                        )
                    }

                    else -> TagEditList(tags.tags)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** The field a new tag is named in, with its add button and, when the name is taken, a line saying so. */
@Composable
private fun NewTagField(isTaken: (String) -> Boolean, onAdd: (String) -> Unit, focusOnOpen: Boolean) {
    var name by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusOnOpen) focusRequester.requestFocus() }
    val tidy = PlaylistTags.tidyName(name)
    val taken = tidy.isNotEmpty() && isTaken(tidy)
    val canAdd = tidy.isNotEmpty() && !taken
    val submit: () -> Unit = {
        if (canAdd) {
            onAdd(tidy)
            name = ""
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = if (taken) 4.dp else 8.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(11.dp))
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = SfIcons.Label,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (name.isEmpty()) {
                Text(
                    text = stringResource(R.string.playlist_tags_new),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BasicTextField(
                value = name,
                onValueChange = { name = it.clippedToTagLength() },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onBackground),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
        }
        IconButton(onClick = submit, enabled = canAdd) {
            Icon(
                imageVector = SfIcons.Add,
                contentDescription = stringResource(R.string.playlist_tags_add),
                tint = if (canAdd) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
                modifier = Modifier.size(20.dp),
            )
        }
    }
    if (taken) {
        Text(
            text = stringResource(R.string.playlist_tags_taken),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 34.dp, end = 22.dp, bottom = 8.dp),
        )
    }
}

/** A tag on the sheet for one playlist: ticked when the playlist has it. */
@Composable
private fun TagTickRow(tag: PlaylistTag, ticked: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = SfIcons.Label,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = tag.name,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Icon(
            imageVector = if (ticked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (ticked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * Every tag, to rename, move or delete. A row is dragged by its handle and
 * trades places with each neighbour it passes the middle of; the new order is
 * kept when it is let go.
 */
@Composable
private fun TagEditList(tags: List<PlaylistTag>) {
    var renaming by remember { mutableStateOf<String?>(null) }
    var confirmingDelete by remember { mutableStateOf<String?>(null) }
    // The held row, the slot it is over and how far the finger is from that
    // slot. Plain remembered state read through the gesture, which outlives
    // every recomposition; the tags themselves are read through [current].
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragTo by remember { mutableIntStateOf(0) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    // The order a row was let go in, shown until the stored tags catch up
    // with it, so the row doesn't flick back to where it came from.
    var settled by remember { mutableStateOf<List<PlaylistTag>?>(null) }
    LaunchedEffect(tags) { settled = null }
    val current by rememberUpdatedState(settled ?: tags)
    val pitch = with(LocalDensity.current) { TAG_ROW_HEIGHT.toPx() }
    val order = current.movedFor(dragged, dragTo)

    order.forEach { tag ->
        key(tag.id) {
            val lifted = dragged == tag.id
            TagEditRow(
                tag = tag,
                renaming = renaming == tag.id,
                onStartRename = {
                    renaming = tag.id
                    confirmingDelete = null
                },
                onRename = { name ->
                    AppSettings.updatePlaylistTags { it.renamed(tag.id, name) }
                    if (renaming == tag.id) renaming = null
                },
                confirmingDelete = confirmingDelete == tag.id,
                onDelete = {
                    if (confirmingDelete == tag.id) {
                        confirmingDelete = null
                        AppSettings.updatePlaylistTags { it.deleted(tag.id) }
                    } else {
                        confirmingDelete = tag.id
                        renaming = null
                    }
                },
                handle = Modifier.pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = {
                            dragged = tag.id
                            dragTo = current.indexOfFirst { it.id == tag.id }.coerceAtLeast(0)
                            dragOffset = 0f
                            renaming = null
                            confirmingDelete = null
                        },
                        onDrag = { change, delta ->
                            change.consume()
                            dragOffset += delta.y
                            val to = (dragTo + (dragOffset / pitch).roundToInt()).coerceIn(0, current.lastIndex)
                            if (to != dragTo) {
                                // The slot moved under the finger; the row stays put.
                                dragOffset -= (to - dragTo) * pitch
                                dragTo = to
                            }
                        },
                        onDragEnd = {
                            val to = dragTo
                            settled = current.movedFor(tag.id, to)
                            dragged = null
                            dragOffset = 0f
                            AppSettings.updatePlaylistTags { it.moved(tag.id, to) }
                        },
                        onDragCancel = {
                            dragged = null
                            dragOffset = 0f
                        },
                    )
                },
                modifier = Modifier
                    .zIndex(if (lifted) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (lifted) dragOffset else 0f
                        shadowElevation = if (lifted) 12f else 0f
                        shape = RoundedCornerShape(12.dp)
                    },
            )
        }
    }
}

/** One tag on the sheet for all of them: its name, its bin and its handle. */
@Composable
private fun TagEditRow(
    tag: PlaylistTag,
    renaming: Boolean,
    onStartRename: () -> Unit,
    onRename: (String) -> Unit,
    confirmingDelete: Boolean,
    onDelete: () -> Unit,
    handle: Modifier,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(TAG_ROW_HEIGHT)
            .background(MaterialTheme.colorScheme.background)
            .padding(start = 22.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = SfIcons.Label,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(16.dp))
        if (renaming) {
            var name by remember { mutableStateOf(TextFieldValue(tag.name, TextRange(tag.name.length))) }
            var focused by remember { mutableStateOf(false) }
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            BasicTextField(
                value = name,
                onValueChange = { name = it.copy(text = it.text.clippedToTagLength()) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onBackground),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onRename(name.text) }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester)
                    // Leaving the field keeps what was typed, as Done does.
                    .onFocusChanged { state ->
                        if (focused && !state.isFocused) onRename(name.text)
                        focused = state.isFocused
                    },
            )
        } else {
            Text(
                text = tag.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClickLabel = stringResource(R.string.rename), onClick = onStartRename)
                    .padding(vertical = 14.dp),
            )
        }
        if (confirmingDelete) {
            Text(
                text = stringResource(R.string.delete),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(onClick = onDelete)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        } else {
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = SfIcons.Trash,
                    contentDescription = stringResource(R.string.playlist_tags_delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.DragHandle,
            contentDescription = stringResource(R.string.drag_to_reorder),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
            modifier = handle
                .padding(horizontal = 12.dp, vertical = 14.dp)
                .size(20.dp),
        )
    }
}

/** These tags with [id], when given, moved to [to]. */
private fun List<PlaylistTag>.movedFor(id: String?, to: Int): List<PlaylistTag> {
    val from = if (id == null) -1 else indexOfFirst { it.id == id }
    if (from < 0) return this
    return toMutableList().apply { add(to.coerceIn(0, lastIndex), removeAt(from)) }
}

/** A name being typed, held to the length a tag can have, never cutting a character in two. */
private fun String.clippedToTagLength(): String {
    val max = PlaylistTags.MAX_NAME_LENGTH
    if (length <= max) return this
    return substring(0, if (this[max - 1].isHighSurrogate()) max - 1 else max)
}

/** Every row the same height, so a dragged one moves a row's worth per neighbour. */
private val TAG_ROW_HEIGHT = 52.dp

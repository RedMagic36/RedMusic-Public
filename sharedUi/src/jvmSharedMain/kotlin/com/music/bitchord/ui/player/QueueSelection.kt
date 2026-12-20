package com.music.bitchord.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource

// Queue multi-select: pick several rows, then remove them, add them to a
// playlist or download them in one go. The idea and the shape of the bar come
// from BitChord's queue selection; the removal and its Undo are Plonker's own,
// over the queue it already had.

/**
 * Which rows of [InlineQueue] are picked. Owned by the queue rather than by its
 * rows, so a row scrolled off screen keeps its tick.
 *
 * Rows are remembered by [QueueTrack.key], which follows an entry through a
 * reorder but changes when it moves to another section (played into history,
 * say). A row that leaves that way drops out of the selection rather than
 * being acted on somewhere the user never picked it.
 */
internal class QueueSelectionState {
    var active by mutableStateOf(false)
        private set
    private var keys by mutableStateOf(emptySet<String>())

    fun start() {
        active = true
        keys = emptySet()
    }

    fun isSelected(track: QueueTrack): Boolean = track.key in keys

    /** The picked rows among [rows], in [rows]' order. */
    fun selected(rows: List<QueueTrack>): List<QueueTrack> = rows.filter(::isSelected)

    fun toggle(track: QueueTrack) {
        keys = if (track.key in keys) keys - track.key else keys + track.key
    }

    fun selectAll(rows: List<QueueTrack>) {
        keys = rows.mapTo(HashSet()) { it.key }
    }

    /** Forgets picks whose rows have left the queue. */
    fun retain(rows: List<QueueTrack>) {
        if (keys.isEmpty()) return
        val live = rows.mapTo(HashSet()) { it.key }
        if (!live.containsAll(keys)) keys = keys.intersect(live)
    }

    fun clear() {
        active = false
        keys = emptySet()
    }
}

/** What the selection bar does with the picked rows. */
internal enum class QueueBulkAction { PLAYLIST, REMOVE, DOWNLOAD }

/**
 * A queue edit that can still be taken back, shown under the queue for as long
 * as its host keeps it set. [id] tells two notices with the same text apart, so
 * a second removal restarts the first one's lifetime.
 */
data class QueueUndoNotice(
    val id: Int,
    val message: String,
    val onUndo: () -> Unit,
)

/** The rows every Select action applies to: everything but what's playing. */
internal val QueueTracks.selectable: List<QueueTrack>
    get() = history + user + context + autoplay

@Composable
internal fun QueueSelectionBar(
    visible: Boolean,
    selectedCount: Int,
    reduceAnimation: Boolean,
    canAddToPlaylist: Boolean,
    canDownload: Boolean,
    onAction: (QueueBulkAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = if (reduceAnimation) EnterTransition.None else expandVertically() + fadeIn(),
        exit = if (reduceAnimation) ExitTransition.None else shrinkVertically() + fadeOut(),
        label = "queueSelectionBar",
        modifier = modifier,
    ) {
        val enabled = selectedCount > 0
        val ink = LocalPlayerInk.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(ink.copy(alpha = 0.12f))
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canAddToPlaylist) {
                BulkActionButton(Icons.AutoMirrored.Rounded.PlaylistAdd, stringResource(Res.string.queue_add_to_playlist), enabled) {
                    onAction(QueueBulkAction.PLAYLIST)
                }
            }
            BulkActionButton(Icons.Rounded.Delete, stringResource(Res.string.queue_selection_remove), enabled) {
                onAction(QueueBulkAction.REMOVE)
            }
            if (canDownload) {
                BulkActionButton(Icons.Rounded.Download, stringResource(Res.string.queue_download), enabled) {
                    onAction(QueueBulkAction.DOWNLOAD)
                }
            }
        }
    }
}

@Composable
private fun RowScope.BulkActionButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val ink = LocalPlayerInk.current
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.38f)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The last removal's Undo, on the same surface as the selection bar. */
@Composable
internal fun QueueUndoBar(
    notice: QueueUndoNotice?,
    reduceAnimation: Boolean,
    modifier: Modifier = Modifier,
) {
    // The last notice, held through the exit animation, which runs after the
    // host has already cleared it. A plain holder: written here, never observed.
    val last = remember { arrayOfNulls<QueueUndoNotice>(1) }
    if (notice != null) last[0] = notice
    AnimatedVisibility(
        visible = notice != null,
        enter = if (reduceAnimation) EnterTransition.None else expandVertically() + fadeIn(),
        exit = if (reduceAnimation) ExitTransition.None else shrinkVertically() + fadeOut(),
        label = "queueUndoBar",
        modifier = modifier,
    ) {
        val current = last[0] ?: return@AnimatedVisibility
        val ink = LocalPlayerInk.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(ink.copy(alpha = 0.12f))
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = current.message,
                style = MaterialTheme.typography.bodyLarge,
                color = ink.copy(alpha = 0.85f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(vertical = 14.dp),
            )
            Text(
                text = stringResource(Res.string.queue_undo),
                style = MaterialTheme.typography.titleSmall,
                color = ink,
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(role = Role.Button, onClick = current.onUndo)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

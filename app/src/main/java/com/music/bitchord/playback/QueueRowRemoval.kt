package com.music.bitchord.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/**
 * Several queue rows taken out together, from the queue's Select, and put back
 * on Undo.
 *
 * What comes back is the very items the player held, with their streams, their
 * tier and their place in a bounded context, not copies rebuilt from the songs,
 * so Undo leaves the queue as it was. That only holds while the queue is still
 * the one the removal left, so Undo checks first: the same index playing, and
 * every remaining row the same item in the same place. Rows added at the end
 * since (a context topping itself up, an AutoPlay refill) don't stand in the
 * way; any other change retires the Undo.
 *
 * One removal is remembered at a time; a newer one replaces it.
 *
 * Undo for a queue edit, kept on the service side, is BitChord's idea (its
 * QueueScreenUndo, GPL-3.0); this is a much smaller take on it, over the queue
 * Plonker already had.
 */
internal class QueueRowRemoval {

    private class Removal(
        val rows: List<Pair<Int, MediaItem>>,
        val remaining: List<MediaItem>,
        val currentIndex: Int,
    )

    private var last: Removal? = null

    /**
     * Removes the rows at [indices] whose item still has the matching entry of
     * [mediaIds]. A row that moved since it was picked is left alone, and the
     * playing row is never removed.
     *
     * @return how many rows were removed.
     */
    fun remove(player: Player, indices: List<Int>, mediaIds: List<String>): Int {
        if (indices.size != mediaIds.size) return 0
        val count = player.mediaItemCount
        val current = player.currentMediaItemIndex
        val rows = indices.indices
            .filter { i ->
                val index = indices[i]
                index in 0 until count && index != current &&
                    player.getMediaItemAt(index).mediaId == mediaIds[i]
            }
            .map { indices[it] }
            .distinct()
            .sorted()
        if (rows.isEmpty()) return 0
        val removed = rows.map { it to player.getMediaItemAt(it) }
        for (run in descendingRuns(rows)) player.removeMediaItems(run.first, run.last + 1)
        // A wrapper that refused, a party's locked controls, changed nothing.
        if (player.mediaItemCount == count) {
            last = null
            return 0
        }
        last = Removal(
            rows = removed,
            remaining = List(player.mediaItemCount) { player.getMediaItemAt(it) },
            currentIndex = player.currentMediaItemIndex,
        )
        return rows.size
    }

    /** Puts the last removal back. False when there is none or the queue has moved on. */
    fun undo(player: Player): Boolean {
        val removal = last ?: return false
        last = null
        val live = List(player.mediaItemCount) { player.getMediaItemAt(it) }
        if (!canRestore(removal.remaining, removal.currentIndex, live, player.currentMediaItemIndex)) return false
        for ((index, items) in ascendingRuns(removal.rows)) player.addMediaItems(index, items)
        return true
    }

    companion object {
        /**
         * [sorted], ascending and without repeats, split into runs of
         * consecutive indices, the last run first: removed in that order, each
         * index still names its row when its turn comes.
         */
        fun descendingRuns(sorted: List<Int>): List<IntRange> {
            val runs = ArrayList<IntRange>()
            var start = -1
            var end = -1
            for (index in sorted) {
                if (start >= 0 && index == end + 1) {
                    end = index
                } else {
                    if (start >= 0) runs += start..end
                    start = index
                    end = index
                }
            }
            if (start >= 0) runs += start..end
            return runs.asReversed()
        }

        /**
         * Removed [rows], ascending by the index each had, grouped into runs
         * that go back in one insert each, first run first. Put back in that
         * order, every row lands on the index it had, since the rows before it
         * are back by then.
         */
        fun <T> ascendingRuns(rows: List<Pair<Int, T>>): List<Pair<Int, List<T>>> {
            val runs = ArrayList<Pair<Int, MutableList<T>>>()
            var previous = Int.MIN_VALUE
            for ((index, item) in rows) {
                if (runs.isNotEmpty() && index == previous + 1) {
                    runs.last().second += item
                } else {
                    runs += index to mutableListOf(item)
                }
                previous = index
            }
            return runs
        }

        /**
         * Whether the queue is still the one a removal left: the same index
         * playing, and each of [remaining] the very same item at the same place.
         * Rows appended after them don't matter.
         */
        fun <T> canRestore(remaining: List<T>, currentIndex: Int, live: List<T>, liveCurrent: Int): Boolean =
            liveCurrent == currentIndex &&
                live.size >= remaining.size &&
                remaining.indices.all { live[it] === remaining[it] }
    }
}

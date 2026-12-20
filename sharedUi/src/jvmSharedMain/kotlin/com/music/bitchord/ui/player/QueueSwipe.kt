package com.music.bitchord.ui.player

/**
 * What a sideways swipe on a queue row does once the finger lifts. Left takes
 * the row out of the queue; right files its song in a playlist and leaves the
 * row where it is. Short of the threshold, or toward an action the row doesn't
 * have, it settles back.
 *
 * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 */
internal enum class QueueSwipe { REMOVE, ADD_TO_PLAYLIST, SETTLE }

internal fun queueSwipeOutcome(
    offset: Float,
    threshold: Float,
    canRemove: Boolean,
    canAdd: Boolean,
): QueueSwipe = when {
    canRemove && offset <= -threshold -> QueueSwipe.REMOVE
    canAdd && offset >= threshold -> QueueSwipe.ADD_TO_PLAYLIST
    else -> QueueSwipe.SETTLE
}

/**
 * Where the row sits after the finger moves by [delta]: only toward an action
 * it has, and to the right no further than [addReach], since a row that stays
 * in the queue has nowhere to slide off to.
 */
internal fun queueSwipeOffset(
    offset: Float,
    delta: Float,
    canRemove: Boolean,
    canAdd: Boolean,
    addReach: Float,
): Float = (offset + delta).coerceIn(
    if (canRemove) Float.NEGATIVE_INFINITY else 0f,
    if (canAdd) addReach.coerceAtLeast(0f) else 0f,
)

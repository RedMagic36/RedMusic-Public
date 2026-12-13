package com.music.bitchord.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** Left takes a queue row out, right files its song in a playlist. */
class QueueSwipeTest {
    private val threshold = 72f
    private val reach = 120f

    @Test
    fun `past the threshold each way does that way's action`() {
        assertEquals(QueueSwipe.REMOVE, queueSwipeOutcome(-80f, threshold, canRemove = true, canAdd = true))
        assertEquals(QueueSwipe.ADD_TO_PLAYLIST, queueSwipeOutcome(80f, threshold, canRemove = true, canAdd = true))
        assertEquals(QueueSwipe.REMOVE, queueSwipeOutcome(-threshold, threshold, canRemove = true, canAdd = false))
        assertEquals(QueueSwipe.ADD_TO_PLAYLIST, queueSwipeOutcome(threshold, threshold, canRemove = false, canAdd = true))
    }

    @Test
    fun `short of the threshold the row settles back`() {
        assertEquals(QueueSwipe.SETTLE, queueSwipeOutcome(-71f, threshold, canRemove = true, canAdd = true))
        assertEquals(QueueSwipe.SETTLE, queueSwipeOutcome(71f, threshold, canRemove = true, canAdd = true))
        assertEquals(QueueSwipe.SETTLE, queueSwipeOutcome(0f, threshold, canRemove = true, canAdd = true))
    }

    @Test
    fun `a way the row can't go does nothing`() {
        // A locked row keeps its song in the queue but can still be added to a playlist.
        assertEquals(QueueSwipe.SETTLE, queueSwipeOutcome(-200f, threshold, canRemove = false, canAdd = true))
        // Without a playlist action, a swipe to the right is no action at all.
        assertEquals(QueueSwipe.SETTLE, queueSwipeOutcome(200f, threshold, canRemove = true, canAdd = false))
    }

    @Test
    fun `the row only slides toward an action it has`() {
        assertEquals(0f, queueSwipeOffset(0f, 30f, canRemove = true, canAdd = false, addReach = reach))
        assertEquals(-30f, queueSwipeOffset(0f, -30f, canRemove = true, canAdd = false, addReach = reach))
        assertEquals(0f, queueSwipeOffset(0f, -30f, canRemove = false, canAdd = true, addReach = reach))
        assertEquals(30f, queueSwipeOffset(0f, 30f, canRemove = false, canAdd = true, addReach = reach))
        assertEquals(0f, queueSwipeOffset(10f, -30f, canRemove = false, canAdd = true, addReach = reach))
        assertEquals(0f, queueSwipeOffset(0f, 50f, canRemove = false, canAdd = false, addReach = reach))
    }

    @Test
    fun `to the right it stops at its reach, to the left it slides on`() {
        assertEquals(reach, queueSwipeOffset(100f, 50f, canRemove = true, canAdd = true, addReach = reach))
        assertEquals(-900f, queueSwipeOffset(-800f, -100f, canRemove = true, canAdd = true, addReach = reach))
        // Back across the middle in one move, from one side to the other.
        assertEquals(-20f, queueSwipeOffset(30f, -50f, canRemove = true, canAdd = true, addReach = reach))
    }
}

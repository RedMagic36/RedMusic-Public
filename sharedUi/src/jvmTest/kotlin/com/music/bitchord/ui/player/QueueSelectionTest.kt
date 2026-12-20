package com.music.bitchord.ui.player

import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueSelectionTest {
    private fun song(id: String, tier: QueueTier) =
        Song(videoId = id, title = id, artist = "Artist", thumbnailUrl = null, queueTier = tier, queueEntryId = id)

    private val queue = listOf(
        song("old", QueueTier.CONTEXT),
        song("now", QueueTier.CONTEXT),
        song("mine", QueueTier.USER_QUEUE),
        song("next", QueueTier.CONTEXT),
        song("auto", QueueTier.AUTOPLAY),
    )

    @Test
    fun `every row but the playing one can be picked`() {
        val tracks = splitQueue(queue, currentIndex = 1, showHistory = true)
        assertEquals(listOf("old", "mine", "next", "auto"), tracks.selectable.map { it.song.videoId })
    }

    @Test
    fun `starting picks nothing, and rows toggle on and off`() {
        val rows = splitQueue(queue, 1).selectable
        val selection = QueueSelectionState()
        selection.start()
        assertTrue(selection.active)
        assertTrue(selection.selected(rows).isEmpty())
        selection.toggle(rows[0])
        selection.toggle(rows[2])
        assertEquals(listOf(rows[0], rows[2]), selection.selected(rows))
        selection.toggle(rows[0])
        assertEquals(listOf(rows[2]), selection.selected(rows))
    }

    @Test
    fun `select all picks every row, in queue order`() {
        val rows = splitQueue(queue, 1).selectable
        val selection = QueueSelectionState()
        selection.start()
        selection.selectAll(rows)
        assertEquals(rows, selection.selected(rows))
    }

    @Test
    fun `a row that left the queue leaves the selection`() {
        val selection = QueueSelectionState()
        selection.start()
        val before = splitQueue(queue, 1).selectable
        selection.selectAll(before)
        // "mine" was played and removed; the rest are still there.
        val after = splitQueue(queue.filterNot { it.videoId == "mine" }, 1).selectable
        selection.retain(after)
        assertEquals(listOf("next", "auto"), selection.selected(after).map { it.song.videoId })
        // Coming back does not bring its tick back.
        assertEquals(listOf("next", "auto"), selection.selected(before).map { it.song.videoId })
    }

    @Test
    fun `clearing ends the selection and forgets it`() {
        val rows = splitQueue(queue, 1).selectable
        val selection = QueueSelectionState()
        selection.start()
        selection.selectAll(rows)
        selection.clear()
        assertFalse(selection.active)
        selection.start()
        assertTrue(selection.selected(rows).isEmpty())
    }
}

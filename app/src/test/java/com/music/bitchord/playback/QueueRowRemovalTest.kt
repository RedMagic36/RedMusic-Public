package com.music.bitchord.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class QueueRowRemovalTest {

    private fun item(id: String): MediaItem = MediaItem.Builder().setMediaId(id).build()

    /** Just enough of a player: a list, a playing index that follows edits before it, and a lock. */
    private class FakeQueue(ids: List<String>, var current: Int, private val locked: () -> Boolean = { false }) {
        val items: MutableList<MediaItem> = ids.mapTo(ArrayList()) { MediaItem.Builder().setMediaId(it).build() }

        @Suppress("UNCHECKED_CAST")
        val player: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItemIndex" -> current
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args[0] as Int]
                "removeMediaItems" -> {
                    if (!locked()) {
                        val from = args[0] as Int
                        val to = args[1] as Int
                        for (i in to - 1 downTo from) items.removeAt(i)
                        if (from < current) current -= (to - from)
                    }
                    null
                }
                "addMediaItems" -> {
                    if (!locked() && args.size == 2) {
                        val index = args[0] as Int
                        val added = args[1] as List<MediaItem>
                        items.addAll(index, added)
                        if (index <= current) current += added.size
                    }
                    null
                }
                else -> null
            }
        } as Player

        val ids: List<String> get() = items.map { it.mediaId }
    }

    @Test
    fun `runs split on gaps and come out last first`() {
        assertEquals(listOf(8..9, 6..6, 1..3), QueueRowRemoval.descendingRuns(listOf(1, 2, 3, 6, 8, 9)))
        assertEquals(emptyList<IntRange>(), QueueRowRemoval.descendingRuns(emptyList()))
    }

    @Test
    fun `undo runs group consecutive rows and come out first first`() {
        val runs = QueueRowRemoval.ascendingRuns(listOf(1 to "a", 2 to "b", 5 to "c", 7 to "d", 8 to "e"))
        assertEquals(listOf(1 to listOf("a", "b"), 5 to listOf("c"), 7 to listOf("d", "e")), runs)
    }

    @Test
    fun `removing then undoing puts the very same items back where they were`() {
        val queue = FakeQueue(listOf("h1", "h2", "now", "u1", "c1", "c2", "c3"), current = 2)
        val before = queue.items.toList()
        val removal = QueueRowRemoval()
        assertEquals(4, removal.remove(queue.player, listOf(0, 3, 5, 6), listOf("h1", "u1", "c2", "c3")))
        assertEquals(listOf("h2", "now", "c1"), queue.ids)
        assertEquals(1, queue.current)
        assertTrue(removal.undo(queue.player))
        assertEquals(before.map { it.mediaId }, queue.ids)
        before.indices.forEach { assertSame(before[it], queue.items[it]) }
        assertEquals(2, queue.current)
        // One Undo per removal.
        assertFalse(removal.undo(queue.player))
    }

    @Test
    fun `the playing row and rows that moved are left alone`() {
        val queue = FakeQueue(listOf("a", "now", "b", "c"), current = 1)
        val removal = QueueRowRemoval()
        // Index 1 is playing; index 3 now holds "c", not the "b" that was picked there.
        assertEquals(1, removal.remove(queue.player, listOf(1, 2, 3), listOf("now", "b", "b")))
        assertEquals(listOf("a", "now", "c"), queue.ids)
    }

    @Test
    fun `undo is refused once the queue has changed`() {
        val queue = FakeQueue(listOf("now", "a", "b", "c"), current = 0)
        val removal = QueueRowRemoval()
        removal.remove(queue.player, listOf(1), listOf("a"))
        queue.items.removeAt(1)
        assertFalse(removal.undo(queue.player))
        assertEquals(listOf("now", "c"), queue.ids)
    }

    @Test
    fun `undo is refused once another track is playing`() {
        val queue = FakeQueue(listOf("now", "a", "b"), current = 0)
        val removal = QueueRowRemoval()
        removal.remove(queue.player, listOf(1), listOf("a"))
        queue.current = 1
        assertFalse(removal.undo(queue.player))
    }

    @Test
    fun `rows appended since do not stand in the way`() {
        val queue = FakeQueue(listOf("now", "a", "b"), current = 0)
        val removal = QueueRowRemoval()
        removal.remove(queue.player, listOf(1), listOf("a"))
        queue.items.add(item("refill"))
        assertTrue(removal.undo(queue.player))
        assertEquals(listOf("now", "a", "b", "refill"), queue.ids)
    }

    @Test
    fun `a player that refuses the edit leaves nothing to undo`() {
        val queue = FakeQueue(listOf("now", "a", "b"), current = 0, locked = { true })
        val removal = QueueRowRemoval()
        assertEquals(0, removal.remove(queue.player, listOf(1, 2), listOf("a", "b")))
        assertFalse(removal.undo(queue.player))
        assertEquals(listOf("now", "a", "b"), queue.ids)
    }

    @Test
    fun `mismatched arguments remove nothing`() {
        val queue = FakeQueue(listOf("now", "a"), current = 0)
        assertEquals(0, QueueRowRemoval().remove(queue.player, listOf(1), emptyList()))
        assertEquals(listOf("now", "a"), queue.ids)
    }
}

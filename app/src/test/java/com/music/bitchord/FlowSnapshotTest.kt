package com.music.bitchord

import com.music.bitchord.data.flow.FlowStore
import com.music.bitchord.data.flow.decodeFlowSkips
import com.music.bitchord.data.flow.decodeFlowSnapshot
import com.music.bitchord.data.flow.encodeFlowSkips
import com.music.bitchord.data.flow.encodeFlowSnapshot
import com.music.bitchord.data.flow.flowOwnerKey
import com.music.bitchord.data.flow.withListen
import com.music.bitchord.data.flow.withSkip
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What Flow keeps between launches, round-tripped without Android: the mix
 * saved one day has to come back the same the next, and skip counts have to
 * stay small and fair.
 *
 * The snapshot cases are adapted from Auris
 * (https://github.com/OreoMuncher45/Auris),
 * app/src/test/java/com/music/bitchord/FlowSnapshotTest.kt. GNU GPL v3.
 */
class FlowSnapshotTest {

    private fun song(
        id: String,
        title: String = "Title $id",
        artist: String = "Artist",
        album: String? = "Album",
        art: String? = "https://art/$id.jpg",
    ) = Song(videoId = id, title = title, artist = artist, thumbnailUrl = art, albumName = album)

    @Test
    fun `round trip keeps every field a row needs`() {
        val back = decodeFlowSnapshot(encodeFlowSnapshot(listOf(song("a"), song("b", album = null, art = null))))
        assertEquals(2, back.size)
        assertEquals("a", back[0].videoId)
        assertEquals("Title a", back[0].title)
        assertEquals("https://art/a.jpg", back[0].thumbnailUrl)
        assertEquals("Album", back[0].albumName)
        assertNull(back[1].thumbnailUrl)
        assertNull(back[1].albumName)
    }

    @Test
    fun `separators inside titles cannot corrupt the parse`() {
        val tricky = "A\u001eB\u001fC"
        val back = decodeFlowSnapshot(encodeFlowSnapshot(listOf(song("a", title = tricky, artist = "X\u001eY"))))
        assertEquals(listOf("a"), back.map { it.videoId })
        // Blanked, not dropped: nothing shifts and nothing splits.
        assertEquals(tricky.length, back[0].title.length)
    }

    @Test
    fun `blank text decodes to nothing`() {
        assertTrue(decodeFlowSnapshot("").isEmpty())
        assertTrue(decodeFlowSnapshot("   ").isEmpty())
        assertTrue(decodeFlowSnapshot(encodeFlowSnapshot(emptyList())).isEmpty())
    }

    @Test
    fun `the snapshot is capped so the preferences stay small`() {
        val back = decodeFlowSnapshot(encodeFlowSnapshot((1..500).map { song("id$it") }))
        assertEquals(FlowStore.MAX_SNAPSHOT, back.size)
        assertEquals("id1", back.first().videoId)
    }

    @Test
    fun `a skip counts one more`() {
        val once = withSkip(emptyMap(), "a", cap = 10)
        assertEquals(mapOf("a" to 1), once)
        assertEquals(mapOf("a" to 2), withSkip(once, "a", cap = 10))
    }

    @Test
    fun `past the cap the fewest-skipped go first, never the one just skipped`() {
        val counts = linkedMapOf("old" to 1, "chronic" to 3, "newer" to 1)
        val next = withSkip(counts, "fresh", cap = 3)
        assertEquals(setOf("chronic", "newer", "fresh"), next.keys)
        // Full of chronic skips, a new one still gets in.
        val full = withSkip(linkedMapOf("x" to 3, "y" to 3), "z", cap = 2)
        assertEquals(setOf("y", "z"), full.keys)
    }

    @Test
    fun `a full listen forgives one skip`() {
        assertEquals(mapOf("a" to 1), withListen(mapOf("a" to 2), "a"))
        assertEquals(emptyMap<String, Int>(), withListen(mapOf("a" to 1), "a"))
        val untouched = mapOf("b" to 2)
        assertEquals(untouched, withListen(untouched, "a"))
    }

    @Test
    fun `skip counts round trip and junk is dropped`() {
        val counts = mapOf("abc_DEF-123" to 2, "xyz" to 1)
        assertEquals(counts, decodeFlowSkips(encodeFlowSkips(counts)))
        assertEquals(mapOf("ok" to 2), decodeFlowSkips("ok=2;bad;=3;nan=x;zero=0"))
        assertTrue(decodeFlowSkips("").isEmpty())
    }

    @Test
    fun `a kept mix is told apart by its listener`() {
        assertEquals(flowOwnerKey("acct:1"), flowOwnerKey("acct:1"))
        assertNotEquals(flowOwnerKey("acct:1"), flowOwnerKey("acct:2"))
        assertNotEquals(flowOwnerKey("acct:1"), flowOwnerKey(null))
        // Compared, never read back.
        assertTrue(!flowOwnerKey("acct:1").contains("acct"))
    }
}

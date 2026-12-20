package com.music.bitchord.data.liked

import com.music.bitchord.data.LikeState
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The saved Liked list. What is written on fetch day must come back the same
 * on restore day, for the account that wrote it and no other, or the "same
 * list after a restart" promise is one the screen cannot tell it broke.
 */
class LikedCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun song(id: String, title: String = "Title $id") = Song(
        videoId = id,
        title = title,
        artist = "Artist",
        thumbnailUrl = "https://art/$id.jpg",
        albumName = "Album",
        durationText = "3:00",
        isExplicit = true,
        artistId = "UC$id",
        albumId = "MPRE$id",
    )

    @Test
    fun `rows round trip every field`() {
        val songs = listOf(song("a"), song("b").copy(isVideo = true))
        val back = decodeLikedRows(encodeLikedRows(songs))
        assertEquals(2, back.size)
        assertEquals("a", back[0].videoId)
        assertEquals("Title a", back[0].title)
        assertEquals("Artist", back[0].artist)
        assertEquals("Album", back[0].albumName)
        assertEquals("https://art/a.jpg", back[0].thumbnailUrl)
        assertEquals("3:00", back[0].durationText)
        assertEquals(true, back[0].isExplicit)
        assertEquals("UCa", back[0].artistId)
        assertEquals("MPREa", back[0].albumId)
        assertFalse(back[0].isVideo)
        assertTrue(back[1].isVideo)
    }

    @Test
    fun `separators inside fields cannot corrupt the parse`() {
        val tricky = listOf(song("a", title = "A\u001eB\u001fC"), song("b"))
        val back = decodeLikedRows(encodeLikedRows(tricky))
        assertEquals(listOf("a", "b"), back.map { it.videoId })
        assertEquals("A B C", back[0].title)
    }

    @Test
    fun `blank text decodes to nothing`() {
        assertTrue(decodeLikedRows("").isEmpty())
        assertTrue(decodeLikedRows("   ").isEmpty())
    }

    @Test
    fun `rows without an id are dropped`() {
        assertTrue(decodeLikedRows("\u001fTitle\u001fArtist").isEmpty())
        assertEquals(1, decodeLikedRows("\u001fTitle\u001fArtist\u001eb\u001fT\u001fA").size)
    }

    @Test
    fun `a row with fewer fields still decodes`() {
        val row = decodeLikedRows("a\u001fTitle\u001fArtist").single()
        assertEquals("a", row.videoId)
        assertNull(row.albumName)
        assertNull(row.artistId)
        assertFalse(row.isVideo)
    }

    @Test
    fun `encode caps at max rows, top of the list first`() {
        val many = (0 until LikedCache.MAX_ROWS + 100).map { song("id$it") }
        val back = decodeLikedRows(encodeLikedRows(many))
        assertEquals(LikedCache.MAX_ROWS, back.size)
        assertEquals("id0", back.first().videoId)
    }

    @Test
    fun `explicit flag survives only as explicit`() {
        val plain = decodeLikedRows(encodeLikedRows(listOf(song("a").copy(isExplicit = null))))
        assertNull(plain.single().isExplicit)
        val falsey = decodeLikedRows(encodeLikedRows(listOf(song("a").copy(isExplicit = false))))
        assertNull(falsey.single().isExplicit)
    }

    @Test
    fun `a saved copy reads back only for the listener who saved it`() {
        val text = encodeLikedFile(listOf(song("a")), "account:profile")
        assertEquals(listOf("a"), decodeLikedFile(text, "account:profile")?.map { it.videoId })
        assertNull(decodeLikedFile(text, "other:profile"))
        assertNull(decodeLikedFile("", "account:profile"))
    }

    @Test
    fun `the listener is stored as a hash, not in the clear`() {
        assertFalse(encodeLikedFile(listOf(song("a")), "account:profile").contains("account"))
    }

    @Test
    fun `fresh likes go on top and known rows keep their place`() {
        val current = listOf(song("b"), song("c"))
        val merged = mergeLikedTop(current, listOf(song("a"), song("c"), song("a")))
        assertEquals(listOf("a", "b", "c"), merged.map { it.videoId })
    }

    @Test
    fun `the store keeps one copy per listener`() = runBlocking {
        LikedCache.init(folder.newFolder())
        LikedCache.write("me", listOf(song("a"), song("b")))
        assertEquals(listOf("a", "b"), LikedCache.read("me")?.map { it.videoId })
        assertNull(LikedCache.read("someone else"))
        assertNull(LikedCache.read(null))
        // Another listener's write replaces the copy rather than mixing into it.
        LikedCache.write("someone else", listOf(song("z")))
        assertNull(LikedCache.read("me"))
        assertEquals(listOf("z"), LikedCache.read("someone else")?.map { it.videoId })
    }

    @Test
    fun `a like lands on top and an unlike leaves`() = runBlocking {
        LikedCache.init(folder.newFolder())
        LikedCache.mergeTop("me", listOf(song("b")))
        LikedCache.mergeTop("me", listOf(song("a"), song("b")))
        assertEquals(listOf("a", "b"), LikedCache.read("me")?.map { it.videoId })
        LikedCache.drop("me", "a")
        assertEquals(listOf("b"), LikedCache.read("me")?.map { it.videoId })
        LikedCache.drop("me", "b")
        assertNull(LikedCache.read("me"))
    }

    @Test
    fun `a heart seeded from the copy is taken back, a rating made here is not`() {
        try {
            LikeState.clear()
            LikeState.seedLiked(setOf("stale", "kept"))
            LikeState.set("disliked", LikeStatus.DISLIKE)
            LikeState.forgetLiked(setOf("stale", "disliked"))
            assertEquals(
                mapOf("kept" to LikeStatus.LIKE, "disliked" to LikeStatus.DISLIKE),
                LikeState.overrides.value,
            )
        } finally {
            LikeState.clear()
        }
    }

    @Test
    fun `an emptied list reads as nothing to show`() = runBlocking {
        LikedCache.init(folder.newFolder())
        LikedCache.write("me", listOf(song("a")))
        LikedCache.write("me", emptyList())
        assertNull(LikedCache.read("me"))
    }
}

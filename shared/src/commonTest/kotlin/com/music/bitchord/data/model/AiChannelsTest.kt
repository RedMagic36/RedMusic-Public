package com.music.bitchord.data.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AiChannelsTest {

    private val list = AiChannelList.parse(
        """
        ! AI Block Community Blocklist (High Confidence)
        ! Format: One channel per line
        @VelvetHours
        @neon.drift-ai
          @spaced_out
        @a
        @00

        @VelvetHours
        """.trimIndent(),
    )

    @Test
    fun keysKeepLettersAndDigitsInLowerCase() {
        assertEquals("velvethours", channelKey("@Velvet.Hours"))
        assertEquals("velvethours", channelKey("Velvet Hours"))
        assertEquals("ビートai", channelKey("ビート AI"))
        assertNull(channelKey(null))
        assertNull(channelKey("  "))
        // Too short to tell an AI channel from a real artist called "A".
        assertNull(channelKey("@a"))
        assertNull(channelKey("00"))
    }

    @Test
    fun theListMatchesNamesToHandles() {
        assertEquals(3, list.size, "comments, blanks, repeats and short handles are not channels")
        assertTrue("Velvet Hours" in list)
        assertTrue("NEON DRIFT AI" in list)
        assertTrue("@spaced_out" in list)
        assertFalse("Velvet" in list)
        assertFalse("A" in list)
        assertFalse(null in list)
        assertFalse("Velvet Hours" in AiChannelList.EMPTY)
    }

    @Test
    fun likelyChannelsJoinTheConfirmedOnes() {
        val likely = AiChannelList.of(sequenceOf("@HazyLoops", "@VelvetHours"))
        val both = list + likely
        assertEquals(4, both.size)
        assertTrue("Hazy Loops" in both)
        assertTrue("Velvet Hours" in both)
        assertSame(list, list + AiChannelList.EMPTY)
        assertSame(likely, AiChannelList.EMPTY + likely)
    }

    private fun song(id: String, artist: String, vararg artists: ArtistRef) =
        Song(videoId = id, title = id, artist = artist, thumbnailUrl = null, artists = artists.toList())

    @Test
    fun aSongGoesWhenAnyCreditIsOnTheList() {
        val songs = listOf(
            song("solo", "Velvet Hours", ArtistRef("Velvet Hours", "UC1")),
            song("feature", "Real Band, Velvet Hours", ArtistRef("Real Band", "UC2"), ArtistRef("Velvet Hours", "UC1")),
            song("upload", "VelvetHours"),
            song("real", "Real Band", ArtistRef("Real Band", "UC2")),
        )
        assertEquals(listOf("real"), songs.withoutAiChannelSongs(list).map { it.videoId })
        assertSame(songs, songs.withoutAiChannelSongs(AiChannelList.EMPTY))
    }

    @Test
    fun anUnlinkedBylineIsMatchedWholeNotSplit() {
        val duo = AiChannelList.of(sequenceOf("@simon"))
        val songs = listOf(song("duo", "Simon & Garfunkel"))
        assertEquals(songs, songs.withoutAiChannelSongs(duo))
    }

    @Test
    fun cardsByListedChannelsLeaveTheirShelf() {
        fun card(title: String, browseId: String?, vararg channels: ArtistRef) =
            ShelfItem(title, "", null, videoId = if (browseId == null) title else null, browseId = browseId, channels = channels.toList())
        val shelves = listOf(
            HomeShelf(
                "Mixed",
                listOf(
                    card("ai song", null, ArtistRef("Velvet Hours", "UC1")),
                    card("Velvet Hours", "UC1"),
                    card("ai playlist", "VLPL1", ArtistRef("neon drift ai", "UC3")),
                    card("real album", "MPRE1", ArtistRef("Real Band", "UC2")),
                ),
            ),
            HomeShelf("All AI", listOf(card("only ai", null, ArtistRef("Spaced Out", "UC4")))),
        )
        val shown = shelves.withoutAiChannels(list)
        assertEquals(listOf("Mixed"), shown.map { it.title }, "a shelf left empty goes too")
        assertEquals(listOf("real album"), shown.single().items.map { it.title })
        assertSame(shelves, shelves.withoutAiChannels(AiChannelList.EMPTY))
    }

    @Test
    fun searchLeavesOutSongsReleasesAndTheChannelsThemselves() {
        val rows = listOf(
            SearchResult.TopTrack(song("top", "Velvet Hours", ArtistRef("Velvet Hours", "UC1"))),
            SearchResult.Track(song("real", "Real Band", ArtistRef("Real Band", "UC2"))),
            SearchResult.Browse(BrowseItem("UC1", "Velvet Hours", "Artist", null, BrowseType.ARTIST)),
            SearchResult.Browse(
                BrowseItem("MPRE1", "Album", "Album • Velvet Hours", null, BrowseType.ALBUM, channels = listOf(ArtistRef("Velvet Hours", "UC1"))),
            ),
            // An album that happens to be titled after the channel is not the channel.
            SearchResult.Browse(BrowseItem("MPRE2", "Velvet Hours", "Album • Real Band", null, BrowseType.ALBUM)),
        )
        val shown = rows.withoutAiChannelResults(list)
        assertEquals(2, shown.size)
        assertEquals("real", (shown[0] as SearchResult.Track).song.videoId)
        assertEquals("MPRE2", (shown[1] as SearchResult.Browse).item.browseId)
    }
}

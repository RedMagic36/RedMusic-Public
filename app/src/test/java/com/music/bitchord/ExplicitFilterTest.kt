package com.music.bitchord

import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.withoutExplicit
import com.music.bitchord.data.model.withoutExplicitResults
import com.music.bitchord.data.model.withoutExplicitSongs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Hide Explicit Content: what each kind of list keeps once YouTube's explicit badge is filtered out. */
class ExplicitFilterTest {

    private fun card(title: String, explicit: Boolean = false) = ShelfItem(
        title = title,
        subtitle = "",
        thumbnailUrl = null,
        videoId = title,
        browseId = null,
        isExplicit = explicit,
    )

    private fun song(id: String, explicit: Boolean?) = Song(
        videoId = id,
        title = id,
        artist = "",
        thumbnailUrl = null,
        isExplicit = explicit,
    )

    private fun album(id: String, explicit: Boolean) =
        BrowseItem(id, id, "", null, BrowseType.ALBUM, isExplicit = explicit)

    @Test
    fun explicitCardsComeOutOfAShelf() {
        val shelf = HomeShelf("Quick picks", listOf(card("clean"), card("explicit", explicit = true)))

        val filtered = listOf(shelf).withoutExplicit()

        assertEquals(listOf("clean"), filtered.single().items.map { it.title })
        assertEquals("Quick picks", filtered.single().title)
    }

    @Test
    fun aShelfLeftEmptyGoesWithThem() {
        val shelf = HomeShelf("Explicit hits", listOf(card("a", explicit = true), card("b", explicit = true)))

        assertEquals(emptyList<HomeShelf>(), listOf(shelf).withoutExplicit())
    }

    @Test
    fun cleanShelvesAreUntouched() {
        val shelves = listOf(HomeShelf("Albums", listOf(card("album"))), HomeShelf("Empty", emptyList()))

        assertEquals(shelves, shelves.withoutExplicit())
    }

    @Test
    fun songsYouTubeSaysNothingAboutStay() {
        val songs = listOf(song("explicit", true), song("clean", false), song("unknown", null))

        assertEquals(listOf("clean", "unknown"), songs.withoutExplicitSongs().map { it.videoId })
    }

    @Test
    fun aListWithNothingExplicitIsHandedBackAsItIs() {
        val songs = listOf(song("clean", false), song("unknown", null))

        assertSame(songs, songs.withoutExplicitSongs())
    }

    @Test
    fun searchDropsExplicitTracksAlbumsAndTheTopResult() {
        val rows = listOf(
            SearchResult.TopTrack(song("top", true)),
            SearchResult.Track(song("explicit", true)),
            SearchResult.Track(song("clean", null)),
            SearchResult.Browse(album("MPREexplicit", explicit = true)),
            SearchResult.Browse(album("MPREclean", explicit = false)),
            SearchResult.Browse(BrowseItem("UC1", "Artist", "", null, BrowseType.ARTIST)),
        )

        val kept = rows.withoutExplicitResults()

        assertEquals(
            listOf(
                SearchResult.Track(song("clean", null)),
                SearchResult.Browse(album("MPREclean", explicit = false)),
                SearchResult.Browse(BrowseItem("UC1", "Artist", "", null, BrowseType.ARTIST)),
            ),
            kept,
        )
    }

    @Test
    fun aPageLosesExplicitSongsShelfCardsAndSuggestions() {
        val page = DetailPage(
            browseId = "VL1",
            title = "Playlist",
            subtitle = "",
            thumbnailUrl = null,
            songs = UiState.Success(listOf(song("explicit", true), song("clean", false))),
            sections = listOf(
                HomeShelf("Singles", listOf(card("single", explicit = true))),
                HomeShelf("Albums", listOf(card("album"), card("explicit album", explicit = true))),
            ),
            suggestedSongs = listOf(song("suggested", true), song("other", null)),
        )

        val filtered = page.withoutExplicit()

        assertEquals(listOf("clean"), (filtered.songs as UiState.Success).data.map { it.videoId })
        assertEquals(listOf("Albums"), filtered.sections.map { it.title })
        assertEquals(listOf("album"), filtered.sections.single().items.map { it.title })
        assertEquals(listOf("other"), filtered.suggestedSongs.map { it.videoId })
        assertEquals(page.copy(songs = filtered.songs, sections = filtered.sections, suggestedSongs = filtered.suggestedSongs), filtered)
    }

    @Test
    fun aPageStillLoadingKeepsItsState() {
        val page = DetailPage("VL1", "Playlist", "", null, songs = UiState.Loading)

        assertEquals(UiState.Loading, page.withoutExplicit().songs)
    }
}

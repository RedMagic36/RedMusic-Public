package com.music.bitchord.data.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which credited artists the track menu can open. Adapted from BitChord
 * (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */
class ArtistCreditsTest {
    private fun song(
        artist: String = "Lead",
        artistId: String? = null,
        artists: List<ArtistRef> = emptyList(),
    ) = Song(
        videoId = "video",
        title = "Title",
        artist = artist,
        thumbnailUrl = null,
        artistId = artistId,
        artists = artists,
    )

    @Test
    fun keepsEveryCreditedArtistInBylineOrder() {
        val artists = song(
            artist = "A, B & C",
            artistId = "a",
            artists = listOf(
                ArtistRef("A", "a"),
                ArtistRef("B", "b"),
                ArtistRef("C", "c"),
            ),
        ).openableArtists()

        assertEquals(listOf("A", "B", "C"), artists.map { it.name })
        assertEquals(listOf("a", "b", "c"), artists.map { it.browseId })
    }

    @Test
    fun foldsTheLeadIntoACreditListThatAlreadyNamesIt() {
        val artists = song(
            artist = "Lisa",
            artistId = "lisa",
            artists = listOf(ArtistRef("Lisa", "lisa")),
        ).openableArtists()

        assertEquals(listOf(ArtistRef("Lisa", "lisa")), artists)
    }

    @Test
    fun addsTheLeadWhenTheRowListedNoCredits() {
        val artists = song(artist = "Lisa", artistId = "lisa").openableArtists()

        assertEquals(listOf(ArtistRef("Lisa", "lisa")), artists)
    }

    @Test
    fun foldsCreditsThatSpellOneArtistDifferently() {
        val artists = song(
            artist = "Beyoncé",
            artistId = "beyonce",
            artists = listOf(
                ArtistRef("Beyonce", "beyonce-1"),
                ArtistRef("BEYONCÉ", "beyonce-2"),
            ),
        ).openableArtists()

        assertEquals(listOf("Beyonce"), artists.map { it.name })
    }

    @Test
    fun keepsArtistsWhoseNamesAreInOtherScriptsApart() {
        val artists = song(
            artist = "아이유, 中島美嘉",
            artists = listOf(
                ArtistRef("아이유", "iu"),
                ArtistRef("中島美嘉", "mika"),
            ),
        ).openableArtists()

        assertEquals(listOf("iu", "mika"), artists.map { it.browseId })
    }

    @Test
    fun aChannelListedTwiceIsOneRow() {
        val artists = song(
            artist = "A",
            artists = listOf(ArtistRef("A", "a"), ArtistRef("A.", "a")),
        ).openableArtists()

        assertEquals(listOf(ArtistRef("A", "a")), artists)
    }

    @Test
    fun leavesOutACreditWithNoChannel() {
        val artists = song(
            artist = "A, B",
            artistId = "a",
            artists = listOf(
                ArtistRef("A", "a"),
                ArtistRef("B"),
                ArtistRef("C", " "),
            ),
        ).openableArtists()

        assertEquals(listOf(ArtistRef("A", "a")), artists)
    }

    @Test
    fun aRowWithNoChannelsOpensNothing() {
        assertTrue(song(artist = "A & B", artists = listOf(ArtistRef("A"), ArtistRef("B"))).openableArtists().isEmpty())
    }
}

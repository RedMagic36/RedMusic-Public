package com.music.bitchord

import com.music.bitchord.data.stats.ArtistFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Genres for the Replay, read from a MusicBrainz artist search.
 *
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */
class ArtistGenresTest {

    private fun artist(
        name: String,
        vararg tags: Pair<String, Int>,
        sortName: String = name,
        aliases: List<String> = emptyList(),
    ) =
        """{"name":"$name","sort-name":"$sortName",""" +
            """"aliases":[${aliases.joinToString(",") { """{"name":"$it"}""" }}],""" +
            """"tags":[${tags.joinToString(",") { (tag, count) -> """{"name":"$tag","count":$count}""" }}]}"""

    private fun search(vararg artists: String) = """{"artists":[${artists.joinToString(",")}]}"""

    @Test
    fun `most voted genres first, non-genres dropped`() {
        val body = search(
            artist("Radiohead", "british" to 40, "rock" to 10, "alternative rock" to 30, "seen live" to 50),
        )
        assertEquals(listOf("Alternative Rock", "Rock"), ArtistFacts.genresFromMusicBrainz(body, "radiohead"))
    }

    @Test
    fun `somebody else with a similar name is not used`() {
        val body = search(artist("Radiohead Tribute Band", "rock" to 5))
        assertTrue(ArtistFacts.genresFromMusicBrainz(body, "Radiohead").isEmpty())
    }

    @Test
    fun `the first artist with the name wins`() {
        val body = search(
            artist("Tribute Band", "pop" to 1),
            artist("Queen", "rock" to 20),
            artist("Queen", "jazz" to 3),
        )
        assertEquals(listOf("Rock"), ArtistFacts.genresFromMusicBrainz(body, "Queen"))
    }

    @Test
    fun `an alias is the same artist`() {
        val body = search(artist("방탄소년단", "k-pop" to 9, sortName = "Bangtan Sonyeondan", aliases = listOf("BTS")))
        assertEquals(listOf("K-Pop"), ArtistFacts.genresFromMusicBrainz(body, "BTS"))
    }

    @Test
    fun `case and accents don't make a different artist`() {
        val body = search(artist("Beyoncé", "r&b" to 12, "pop" to 8))
        assertEquals(listOf("R&B", "Pop"), ArtistFacts.genresFromMusicBrainz(body, "beyonce"))
    }

    @Test
    fun `nothing usable in the response gives nothing`() {
        assertTrue(ArtistFacts.genresFromMusicBrainz("""{"artists":[]}""", "x").isEmpty())
        assertTrue(ArtistFacts.genresFromMusicBrainz("not json", "x").isEmpty())
        assertTrue(ArtistFacts.genresFromMusicBrainz("""{"artists":"none"}""", "x").isEmpty())
        assertTrue(ArtistFacts.genresFromMusicBrainz(search(artist("X", "rock" to 3)), " ").isEmpty())
    }

    @Test
    fun `odd entries are skipped rather than ending the read`() {
        val body = """{"artists":[7,{"name":null,"tags":[{"name":"rock","count":1}]},""" +
            """{"name":"Muse","tags":["rock",{"count":4},{"name":"alternative rock","count":"many"},""" +
            """{"name":"rock","count":2}]}]}"""
        assertEquals(listOf("Rock", "Alternative Rock"), ArtistFacts.genresFromMusicBrainz(body, "Muse"))
    }

    @Test
    fun `quotes in a name can't break out of the phrase`() {
        assertEquals("\"The \\\"Band\\\"\"", ArtistFacts.musicBrainzQuery(""" The "Band" """))
        assertEquals("\"AC\\\\DC\"", ArtistFacts.musicBrainzQuery("AC\\DC"))
    }
}

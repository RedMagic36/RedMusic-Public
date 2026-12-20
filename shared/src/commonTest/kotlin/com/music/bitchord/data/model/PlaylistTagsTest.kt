package com.music.bitchord.data.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlaylistTagsTest {

    private val start = PlaylistTags.EMPTY
        .added("Workout", id = "t1")
        .added("Chill", id = "t2")
        .added("Car", id = "t3")

    @Test
    fun namesAreTidiedAndNeverTakenTwice() {
        val tags = PlaylistTags.EMPTY.added("  Late   night ", id = "a")
        assertEquals(listOf(PlaylistTag("a", "Late night")), tags.tags)
        assertSame(tags, tags.added("late NIGHT", id = "b"))
        assertSame(tags, tags.added("   ", id = "c"))
        assertEquals("a", tags.named(" LATE night")?.id)

        val long = PlaylistTags.tidyName("x".repeat(40))
        assertEquals(PlaylistTags.MAX_NAME_LENGTH, long.length)
        // A character made of two chars is left whole or left out, never halved.
        val emoji = PlaylistTags.tidyName("x".repeat(PlaylistTags.MAX_NAME_LENGTH - 1) + "🎵")
        assertEquals("x".repeat(PlaylistTags.MAX_NAME_LENGTH - 1), emoji)
    }

    @Test
    fun addingOnAPlaylistTagsIt() {
        val tags = start.added("Gym", playlistId = "VLPL1", id = "t4")
        assertEquals(listOf("Gym"), tags.tagsOf("VLPL1").map { it.name })
        // The name of a tag that is there already means that tag.
        val again = tags.added("workout", playlistId = "VLPL1", id = "t5")
        assertEquals(4, again.tags.size)
        assertEquals(listOf("Workout", "Gym"), again.tagsOf("VLPL1").map { it.name })
    }

    @Test
    fun togglingGivesAndTakesAway() {
        val on = start.toggled("VLPL1", "t2").toggled("VLPL1", "t1")
        // In the Library's order, not the order they were given.
        assertEquals(listOf("t1", "t2"), on.tagsOf("VLPL1").map { it.id })
        val off = on.toggled("VLPL1", "t1").toggled("VLPL1", "t2")
        assertTrue(off.tagsOf("VLPL1").isEmpty())
        assertTrue(off.assigned.isEmpty())
        assertSame(on, on.toggled("VLPL1", "nope"))
    }

    @Test
    fun youtubesVlPrefixIsTheSamePlaylist() {
        val tags = start.toggled("VLPL1", "t1")
        assertTrue(tags.has("PL1", "t1"))
        assertTrue(tags.toggled("PL1", "t1").assigned.isEmpty())
        assertTrue(start.toggled("PL2", "t3").has("VLPL2", "t3"))
    }

    @Test
    fun renamingKeepsTheTagOnItsPlaylists() {
        val tags = start.toggled("VLPL1", "t2").renamed("t2", "Calm")
        assertEquals(listOf("Calm"), tags.tagsOf("VLPL1").map { it.name })
        // Not onto another tag's name, but a tag may change its own case.
        assertSame(tags, tags.renamed("t2", "WORKOUT"))
        assertEquals("CALM", tags.renamed("t2", "CALM").tags[1].name)
        assertSame(tags, tags.renamed("t2", " "))
        assertSame(tags, tags.renamed("nope", "Other"))
    }

    @Test
    fun deletingTakesTheTagOffEveryPlaylist() {
        val tags = start.toggled("VLPL1", "t1").toggled("VLPL1", "t2").toggled("VLPL2", "t1")
        val left = tags.deleted("t1")
        assertEquals(listOf("t2", "t3"), left.tags.map { it.id })
        assertEquals(listOf("t2"), left.tagsOf("VLPL1").map { it.id })
        // A playlist left with no tags isn't kept around.
        assertFalse("PL2" in left.assigned)
    }

    @Test
    fun movingReordersWithinTheEnds() {
        assertEquals(listOf("t3", "t1", "t2"), start.moved("t3", 0).tags.map { it.id })
        assertEquals(listOf("t2", "t3", "t1"), start.moved("t1", 99).tags.map { it.id })
        assertSame(start, start.moved("t2", 1))
        assertSame(start, start.moved("nope", 0))
    }

    @Test
    fun aShelfNarrowsToTheTaggedPlaylists() {
        val shelf = HomeShelf(
            title = "Playlists",
            items = listOf("VLPL1", "VLPL2", "VLPL3").map { id ->
                ShelfItem(title = id, subtitle = "", thumbnailUrl = null, videoId = null, browseId = id)
            } + ShelfItem(title = "No id", subtitle = "", thumbnailUrl = null, videoId = null, browseId = null),
        )
        val tags = start.toggled("VLPL1", "t1").toggled("PL3", "t1").toggled("VLPL2", "t2")
        assertEquals(listOf("VLPL1", "VLPL3"), tags.tagged(shelf, "t1").items.map { it.browseId })
        assertSame(shelf, tags.tagged(shelf, null))
        assertTrue(tags.tagged(shelf, "t3").items.isEmpty())
    }

    @Test
    fun whatIsWrittenReadsBack() {
        val tags = start.toggled("VLPL1", "t1").toggled("VLPL1", "t3").moved("t3", 0)
        assertEquals(tags, PlaylistTags.decode(tags.encode()))
        assertEquals(PlaylistTags.EMPTY, PlaylistTags.decode(null))
        assertEquals(PlaylistTags.EMPTY, PlaylistTags.decode("not json"))
    }

    @Test
    fun readingBackDropsWhatCannotStand() {
        val stored = """
            {"tags":[{"id":"t1","name":"Workout"},{"id":"t1","name":"Again"},{"id":"t2","name":" workout "},
            {"id":"t3","name":"  "},{"id":"t4","name":"Car"}],
            "assigned":{"VLPL1":["t1","t2","gone"],"PL1":["t4"],"PL2":["gone"]},"later":true}
        """.trimIndent()
        val tags = PlaylistTags.decode(stored)
        assertEquals(listOf(PlaylistTag("t1", "Workout"), PlaylistTag("t4", "Car")), tags.tags)
        assertEquals(mapOf("PL1" to listOf("t1", "t4")), tags.assigned)
    }
}

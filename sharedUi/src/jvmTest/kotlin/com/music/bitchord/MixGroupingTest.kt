package com.music.bitchord

import com.music.bitchord.data.model.KeyedMix
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.ui.screens.groupMixes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins how the Radio page sorts YouTube Music's "Mixed for you" cards. */
class MixGroupingTest {

    private fun mix(id: String, english: String?, shown: String = english.orEmpty()) = KeyedMix(
        ShelfItem(title = shown, subtitle = "", thumbnailUrl = null, videoId = null, browseId = id),
        english,
    )

    @Test
    fun namedMixesBecomeTilesInAFixedOrder() {
        val sections = groupMixes(
            listOf(mix("a", "Replay Mix"), mix("b", "My Supermix"), mix("c", "Discover Mix")),
        )
        assertEquals(listOf("My Supermix", "Discover Mix", "Replay Mix"), sections.stations.map { it.title })
        assertTrue(sections.yours.isEmpty())
        assertTrue(sections.moods.isEmpty())
    }

    @Test
    fun aMoodsMixesGatherUnderItsNameWithTheSupermixFirst() {
        val sections = groupMixes(
            listOf(
                mix("a", "Chill Mix 2"),
                mix("b", "Chill Supermix"),
                mix("c", "Chill Mix 1"),
                mix("d", "Feel Good Mix 1"),
            ),
        )
        assertEquals(listOf("chill", "feel good"), sections.moods.map { it.key })
        assertEquals(listOf("Chill Supermix", "Chill Mix 1", "Chill Mix 2"), sections.moods[0].items.map { it.title })
        assertEquals("Chill", sections.moods[0].name)
    }

    @Test
    fun myMixesAndTheNamedOnesAreTheListenersOwn() {
        val sections = groupMixes(listOf(mix("a", "My Mix 1"), mix("b", "Modern Punjabi Beats")))
        assertEquals(listOf("My Mix 1", "Modern Punjabi Beats"), sections.yours.map { it.title })
        assertTrue(sections.moods.isEmpty())
    }

    @Test
    fun aTranslatedMoodIsHeadedByWhatItsMixesShare() {
        val sections = groupMixes(
            listOf(
                mix("a", "Chill Mix 1", shown = "Mix D\u00e9tente 1"),
                mix("b", "Chill Mix 2", shown = "Mix D\u00e9tente 2"),
            ),
        )
        assertEquals("Mix D\u00e9tente", sections.moods.single().name)
    }

    @Test
    fun aCardWithNoEnglishTitleIsLeftOut() {
        // A translated mood mix with no English title to tell its kind by
        // would otherwise pass for one of the listener's own. Adapted from
        // Auris (https://github.com/OreoMuncher45/Auris, GNU GPL v3).
        val sections = groupMixes(
            listOf(
                mix("d", "Discover Mix", shown = "Mix D\u00e9couverte"),
                mix("c", null, shown = "Mix D\u00e9tente 1"),
                mix("m", "My Mix 1", shown = "Mon mix 1"),
            ),
        )
        assertEquals(listOf("d"), sections.stations.map { it.browseId })
        assertEquals(listOf("m"), sections.yours.map { it.browseId })
        assertTrue(sections.moods.isEmpty())
    }

    @Test
    fun theSameMixTwiceIsShownOnce() {
        assertEquals(1, groupMixes(listOf(mix("a", "Discover Mix"), mix("a", "Discover Mix"))).stations.size)
    }

    @Test
    fun noMixesIsAnEmptyPage() {
        assertTrue(groupMixes(emptyList()).isEmpty)
    }
}

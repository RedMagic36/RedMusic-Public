package com.music.bitchord

import com.music.bitchord.data.flow.FlowConfig
import com.music.bitchord.data.flow.FlowEngine
import com.music.bitchord.data.flow.FlowMood
import com.music.bitchord.data.flow.FlowRules
import com.music.bitchord.data.flow.FlowStatus
import com.music.bitchord.data.flow.FlowTuner
import com.music.bitchord.data.flow.genreHints
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.ui.navigation.withFlowShelf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Flow's rules and its mix builder, run without Android or the network: the
 * radio is a stand-in that answers from a table.
 *
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris),
 * app/src/test/java/com/music/bitchord/FlowTest.kt. GNU GPL v3.
 */
class FlowTest {

    private fun song(id: String, title: String = "Title $id", artist: String = "Artist $id") =
        Song(videoId = id, title = title, artist = artist, thumbnailUrl = null)

    private fun songs(prefix: String, count: Int) = (1..count).map { song("$prefix$it") }

    /** A radio that answers from [table] and remembers what it was asked for. */
    private class FakeRadio(private val table: (String) -> List<Song>) {
        val asked = mutableListOf<String>()
        fun answer(videoId: String): List<Song> {
            asked += videoId
            return table(videoId)
        }
    }

    // ---- Opening: 16 favorites together, or 10 followed artists ----

    @Test
    fun `flow opens at 16 favorites together`() {
        assertTrue(FlowRules.isUnlocked(16, 0))
        assertTrue(FlowRules.isUnlocked(10, 6))
        assertFalse(FlowRules.isUnlocked(15, 0))
    }

    @Test
    fun `flow opens at 10 followed artists alone`() {
        assertTrue(FlowRules.isUnlocked(0, 10))
        assertFalse(FlowRules.isUnlocked(0, 9))
    }

    @Test
    fun `status counts down to opening`() {
        assertEquals(6, FlowStatus(unlocked = false, favTrackCount = 8, favArtistCount = 2).neededMore)
        assertEquals(0, FlowStatus(unlocked = true, favTrackCount = 20, favArtistCount = 0).neededMore)
    }

    // ---- Skips ----

    @Test
    fun `leaving a track early is a skip and playing on is not`() {
        assertTrue(FlowRules.isQuickSkip(playedMs = 10_000, durationMs = 200_000))
        // Past the first 40 percent: a listen.
        assertFalse(FlowRules.isQuickSkip(playedMs = 100_000, durationMs = 200_000))
        // Forty-five seconds of a ten-minute track is still a skip.
        assertTrue(FlowRules.isQuickSkip(playedMs = 45_000, durationMs = 600_000))
        // An unknown length leaves only the thirty seconds to go by.
        assertFalse(FlowRules.isQuickSkip(playedMs = 45_000, durationMs = 0))
        assertTrue(FlowRules.isQuickSkip(playedMs = 20_000, durationMs = 0))
    }

    // ---- Tuner ----

    @Test
    fun `tuner switches genres off and on`() {
        val off = FlowTuner().toggleGenre("Rock", false)
        assertFalse(off.isGenreEnabled("rock"))
        assertTrue(off.toggleGenre("Rock", true).isGenreEnabled("Rock"))
    }

    @Test
    fun `tuner clamps its sliders`() {
        assertEquals(1f, FlowTuner().withDiscovery(2f).discovery)
        assertEquals(0f, FlowTuner().withDiscovery(-1f).discovery)
        assertEquals(1f, FlowTuner().withMemory(3f).memory)
    }

    @Test
    fun `config starts as the whole unfiltered mix`() {
        assertEquals(FlowMood.FLOW, FlowConfig().mood)
    }

    // ---- Exclusions: bans, dislikes, chronic skips, switched-off genres ----

    @Test
    fun `banned and disliked tracks never play`() {
        val a = song("a")
        assertTrue(FlowEngine.isExcluded(a, setOf("a"), emptyMap(), emptyMap(), FlowTuner()))
        assertTrue(FlowEngine.isExcluded(a, emptySet(), mapOf("a" to LikeStatus.DISLIKE), emptyMap(), FlowTuner()))
        assertFalse(FlowEngine.isExcluded(a, emptySet(), emptyMap(), emptyMap(), FlowTuner()))
    }

    @Test
    fun `three skips keep a track out and two demote it`() {
        val a = song("a")
        val tuner = FlowTuner()
        assertTrue(FlowEngine.isExcluded(a, emptySet(), emptyMap(), mapOf("a" to 3), tuner))
        val demoted = FlowEngine.score(a, emptySet(), emptyMap(), mapOf("a" to 2), tuner, emptyList())
        val fresh = FlowEngine.score(a, emptySet(), emptyMap(), emptyMap(), tuner, emptyList())
        assertTrue(demoted < fresh)
    }

    @Test
    fun `a switched-off genre keeps its artists out`() {
        val a = song("a", "Rock anthem", "Some Band")
        val tuner = FlowTuner().toggleGenre("rock", false)
        assertTrue(FlowEngine.isExcluded(a, emptySet(), emptyMap(), emptyMap(), tuner, genreOf = { listOf("Rock") }))
    }

    // ---- Ordering ----

    @Test
    fun `favorites outrank fresh tracks`() {
        val tuner = FlowTuner()
        val favScore = FlowEngine.score(song("fav"), setOf("fav"), emptyMap(), emptyMap(), tuner, emptyList())
        val freshScore = FlowEngine.score(song("new"), setOf("fav"), emptyMap(), emptyMap(), tuner, emptyList())
        assertTrue(favScore > freshScore)
    }

    @Test
    fun `the local pool puts favorites first and spreads artists`() {
        val tracks = listOf(
            song("1", "One", "Same Artist"),
            song("2", "Two", "Same Artist"),
            song("3", "Three", "Same Artist"),
            song("4", "Four", "Other Artist"),
        )
        val ordered = FlowEngine.orderLocalPool(
            pool = tracks,
            favIds = setOf("4"),
            history = emptyList(),
            skipCounts = emptyMap(),
            tuner = FlowTuner(),
            mood = FlowMood.FLOW,
            limit = 4,
            random = Random(0),
        )
        assertEquals("4", ordered.first().videoId)
        assertTrue(ordered.take(3).map { it.artist }.toSet().size > 1)
    }

    @Test
    fun `no artist plays three times running while another can come between`() {
        val solo = (1..6).map { song("s$it", artist = "Solo") }
        val others = (1..2).map { song("o$it", artist = "Other $it") }
        val ordered = FlowEngine.orderLocalPool(
            pool = solo + others,
            favIds = solo.mapTo(HashSet()) { it.videoId },
            history = emptyList(),
            skipCounts = emptyMap(),
            tuner = FlowTuner(),
            mood = FlowMood.FLOW,
            limit = 8,
            random = Random(1),
        )
        assertEquals(8, ordered.size)
        ordered.windowed(3).forEach { run -> assertTrue(run.map { it.artist }.toSet().size > 1) }
    }

    @Test
    fun `a mood lifts its genres`() {
        val hints = FlowMood.CHILL.genreHints()
        val genreOf: (String) -> List<String> = { if (it == "Ambient Band") listOf("Ambient") else listOf("Pop") }
        val tuner = FlowTuner()
        val chill = FlowEngine.score(song("c", "Midnight", "Ambient Band"), emptySet(), emptyMap(), emptyMap(), tuner, hints, genreOf)
        val plain = FlowEngine.score(song("p", "Hit", "Pop Star"), emptySet(), emptyMap(), emptyMap(), tuner, hints, genreOf)
        assertTrue(chill > plain)
    }

    @Test
    fun `memory scales how much recent plays count`() {
        val h = song("h")
        val rank = mapOf("h" to 0)
        val low = FlowEngine.score(h, emptySet(), rank, emptyMap(), FlowTuner().withMemory(0f), emptyList())
        val high = FlowEngine.score(h, emptySet(), rank, emptyMap(), FlowTuner().withMemory(1f), emptyList())
        assertTrue(high > low)
    }

    // ---- Discovery's ends are promises, not boosts ----

    @Test
    fun `full adventurous opens with no liked tracks`() {
        val ordered = FlowEngine.orderLocalPool(
            pool = listOf(song("fav"), song("new")),
            favIds = setOf("fav"),
            history = emptyList(),
            skipCounts = emptyMap(),
            tuner = FlowTuner().withDiscovery(1f),
            mood = FlowMood.FLOW,
            limit = 10,
            random = Random(0),
        )
        assertEquals(listOf("new"), ordered.map { it.videoId })
    }

    @Test
    fun `full personal opens with no fresh tracks`() {
        val ordered = FlowEngine.orderLocalPool(
            pool = listOf(song("fav"), song("new")),
            favIds = setOf("fav"),
            history = emptyList(),
            skipCounts = emptyMap(),
            tuner = FlowTuner().withDiscovery(0f),
            mood = FlowMood.FLOW,
            limit = 10,
            random = Random(0),
        )
        assertEquals(listOf("fav"), ordered.map { it.videoId })
    }

    // ---- Tags ----

    @Test
    fun `flow's tags lead back to its page from Home`() {
        val tagged = FlowEngine.tagFlow(listOf(song("a").copy(queueEntryId = "old"))).single()
        assertEquals(FlowRules.FLOW_RADIO_NAME, tagged.radioName)
        assertEquals(FlowRules.FLOW_RADIO_NAME, tagged.playbackSource)
        assertEquals(FlowRules.FLOW_BROWSE_ID, tagged.playbackSourceId)
        assertEquals(PlaybackSourceType.HOME, tagged.playbackSourceType)
        // The queue hands out its own entries, as for any list.
        assertNull(tagged.queueEntryId)
    }

    // ---- A new mix ----

    @Test
    fun `a new mix opens with the listener's own tracks and widens with the radio`() = runBlocking {
        val radio = FakeRadio { songs("new", 30) }
        val mix = FlowEngine.buildInitialQueue(
            seeds = FlowEngine.SeedPool(favorites = songs("fav", 20)),
            radio = { radio.answer(it) },
        )
        assertTrue(mix.size > 12)
        assertTrue(mix.take(12).all { it.videoId.startsWith("fav") })
        assertTrue(mix.any { it.videoId.startsWith("new") })
        assertEquals(mix.size, mix.distinctBy { it.videoId }.size)
        assertTrue(mix.size <= FlowEngine.INITIAL_TRACKS)
        assertTrue(mix.all { it.playbackSourceId == FlowRules.FLOW_BROWSE_ID })
        // Seeded off the listener's own tracks, never off a fresh find.
        assertTrue(radio.asked.isNotEmpty() && radio.asked.all { it.startsWith("fav") })
    }

    @Test
    fun `banned, disliked and thrice-skipped tracks stay out of a new mix`() = runBlocking {
        val mix = FlowEngine.buildInitialQueue(
            seeds = FlowEngine.SeedPool(favorites = songs("fav", 20)),
            likeStatuses = mapOf("fav2" to LikeStatus.DISLIKE, "new2" to LikeStatus.DISLIKE),
            bannedIds = setOf("fav1", "new1"),
            skipCounts = mapOf("fav3" to 3, "new3" to 3),
            radio = { songs("new", 30) },
        )
        val ids = mix.mapTo(HashSet()) { it.videoId }
        listOf("fav1", "fav2", "fav3", "new1", "new2", "new3").forEach { assertFalse(it, it in ids) }
        assertTrue(mix.isNotEmpty())
    }

    @Test
    fun `full personal builds from likes and plays alone, without the radio`() = runBlocking {
        val radio = FakeRadio { songs("new", 10) }
        val mix = FlowEngine.buildInitialQueue(
            seeds = FlowEngine.SeedPool(
                favorites = songs("fav", 45),
                history = songs("hist", 10),
                quickPicks = songs("pick", 10),
            ),
            config = FlowConfig(tuner = FlowTuner().withDiscovery(0f)),
            radio = { radio.answer(it) },
        )
        assertTrue(radio.asked.isEmpty())
        assertEquals(FlowEngine.INITIAL_TRACKS, mix.size)
        assertTrue(mix.all { it.videoId.startsWith("fav") || it.videoId.startsWith("hist") })
    }

    @Test
    fun `full adventurous keeps likes and plays out of the radio's share too`() = runBlocking {
        val favorites = songs("fav", 10)
        val history = songs("hist", 5)
        // A radio that hands the listener's own tracks back along with new ones.
        val radio = FakeRadio { favorites + history + songs("new", 20) }
        val mix = FlowEngine.buildInitialQueue(
            seeds = FlowEngine.SeedPool(favorites = favorites, history = history, quickPicks = songs("pick", 4)),
            config = FlowConfig(tuner = FlowTuner().withDiscovery(1f)),
            radio = { radio.answer(it) },
        )
        assertTrue(mix.any { it.videoId.startsWith("new") })
        assertTrue(mix.none { it.videoId.startsWith("fav") || it.videoId.startsWith("hist") })
    }

    @Test
    fun `full adventurous with no fresh finds at hand seeds the radio off the listener's own`() = runBlocking {
        val radio = FakeRadio { songs("new", 20) }
        val mix = FlowEngine.buildInitialQueue(
            seeds = FlowEngine.SeedPool(favorites = songs("fav", 10)),
            config = FlowConfig(tuner = FlowTuner().withDiscovery(1f)),
            radio = { radio.answer(it) },
        )
        assertTrue(radio.asked.isNotEmpty() && radio.asked.all { it.startsWith("fav") })
        assertTrue(mix.isNotEmpty() && mix.all { it.videoId.startsWith("new") })
    }

    @Test
    fun `a radio that fails leaves the mix to the listener's own tracks`() = runBlocking {
        val mix = FlowEngine.buildInitialQueue(
            seeds = FlowEngine.SeedPool(favorites = songs("fav", 20)),
            radio = { throw java.io.IOException("offline") },
        )
        assertTrue(mix.isNotEmpty() && mix.all { it.videoId.startsWith("fav") })
    }

    @Test
    fun `an account with nothing of its own gets the home feed's tracks`() = runBlocking {
        val picks = songs("pick", 5)
        val mix = FlowEngine.buildInitialQueue(
            seeds = FlowEngine.SeedPool(quickPicks = picks),
            radio = { error("the radio has nothing to be seeded from") },
        )
        assertEquals(picks.map { it.videoId }, mix.map { it.videoId })
    }

    // ---- Growing a mix ----

    @Test
    fun `growing a mix appends new radio tracks and nothing banned`() = runBlocking {
        val current = FlowEngine.tagFlow(songs("fav", 5))
        val grown = FlowEngine.topUp(
            current = current,
            bannedIds = setOf("new1"),
            radio = { songs("new", 20) },
        )
        assertEquals(current, grown.take(5))
        assertEquals(FlowEngine.TOPUP_TRACKS, grown.size - current.size)
        assertFalse(grown.any { it.videoId == "new1" })
        assertTrue(grown.all { it.playbackSourceId == FlowRules.FLOW_BROWSE_ID })
    }

    @Test
    fun `full personal grows from likes not yet in the mix, never the radio`() = runBlocking {
        val favorites = songs("fav", 30)
        val current = FlowEngine.tagFlow(favorites.take(10))
        val grown = FlowEngine.topUp(
            current = current,
            seeds = FlowEngine.SeedPool(favorites = favorites),
            config = FlowConfig(tuner = FlowTuner().withDiscovery(0f)),
            radio = { error("the radio must not be asked") },
        )
        val added = grown.drop(current.size)
        assertEquals(FlowEngine.TOPUP_TRACKS, added.size)
        assertTrue(added.all { it.videoId.startsWith("fav") })
        assertTrue(added.none { a -> current.any { it.videoId == a.videoId } })
    }

    @Test
    fun `full adventurous growth leaves the listener's own tracks out`() = runBlocking {
        val favorites = songs("fav", 10)
        val current = FlowEngine.tagFlow(songs("new", 3))
        val grown = FlowEngine.topUp(
            current = current,
            seeds = FlowEngine.SeedPool(favorites = favorites),
            config = FlowConfig(tuner = FlowTuner().withDiscovery(1f)),
            radio = { favorites + songs("more", 20) },
        )
        val added = grown.drop(current.size)
        assertTrue(added.isNotEmpty())
        assertTrue(added.none { it.videoId.startsWith("fav") })
    }

    @Test
    fun `a radio with nothing new leaves the mix as it was`() = runBlocking {
        val current = FlowEngine.tagFlow(songs("fav", 5))
        assertEquals(current, FlowEngine.topUp(current = current, radio = { emptyList() }))
    }

    // ---- Home ----

    @Test
    fun `flow's shelf goes in after Home's lead shelf`() {
        fun shelf(title: String) = HomeShelf(title = title, items = emptyList())
        val flow = shelf("Flow")
        val home = UiState.Success(listOf(shelf("Recents"), shelf("Quick picks")))
        assertEquals(
            listOf("Recents", "Flow", "Quick picks"),
            (withFlowShelf(home, flow) as UiState.Success).data.map { it.title },
        )
        assertEquals(
            listOf("Flow"),
            (withFlowShelf(UiState.Success(emptyList()), flow) as UiState.Success).data.map { it.title },
        )
        assertSame(home, withFlowShelf(home, null))
        assertEquals(UiState.Loading, withFlowShelf(UiState.Loading, flow))
    }
}

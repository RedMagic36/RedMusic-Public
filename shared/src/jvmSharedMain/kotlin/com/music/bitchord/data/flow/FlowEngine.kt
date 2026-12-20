/*
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris),
 * shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/flow/FlowEngine.kt.
 * GNU GPL v3, like this project.
 */
package com.music.bitchord.data.flow

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.QueueBuilder
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min
import kotlin.random.Random

/**
 * Builds Flow mixes from the listener's own signals and YouTube's radio.
 *
 * Signals, all optional:
 * - favorites: liked and saved tracks, the backbone of the mix
 * - history: recent plays, newest first, weighted by the Memory slider
 * - quickPicks: fresh recommendations, the discovery pool
 * - likeStatuses: ratings; a dislike keeps a track out
 * - bannedIds: tracks the listener took out of Flow, never back
 * - skipCounts: skips per track; 2 demote it, 3 keep it out
 * - genreOf: an artist's genres, for moods and the Tuner's genre switches
 *
 * Once the mix runs out, AutoPlay carries on from its last track, so Flow
 * never stops; the page grows the list itself through [topUp].
 */
object FlowEngine {

    const val INITIAL_TRACKS = 50
    const val TOPUP_TRACKS = 10

    /** The most a mix grows to on its page; past it, AutoPlay is what carries on. */
    const val MAX_TRACKS = 300

    /** How many of the home feed's tracks go into the discovery pool. */
    const val PICK_POOL = 60
    private const val LOCAL_OPENING = 12
    private const val RADIO_PER_SEED = 6
    private const val SKIP_EXCLUDE_AFTER = 3
    private const val SKIP_DEMOTE_AFTER = 2
    private const val PERSONAL_ONLY_BELOW = 0.15f
    private const val FRESH_ONLY_ABOVE = 0.85f

    data class SeedPool(
        val favorites: List<Song> = emptyList(),
        val history: List<Song> = emptyList(),
        val quickPicks: List<Song> = emptyList(),
    )

    /** Where a candidate goes in the mix: higher plays sooner. Pure, so tests need no network. */
    fun score(
        candidate: Song,
        favIds: Set<String>,
        historyRank: Map<String, Int>,
        skipCounts: Map<String, Int>,
        tuner: FlowTuner,
        moodHints: List<String>,
        genreOf: (String) -> List<String> = { emptyList() },
    ): Double {
        var s = 1.0
        if (candidate.videoId in favIds) s += 4.0
        historyRank[candidate.videoId]?.let { rank ->
            // The newest play (rank 0) counts most and the weight fades over
            // about twenty plays, scaled by Memory: all-time barely hears
            // recent plays, recent lets them lead.
            val memory = tuner.memory.coerceIn(0f, 1f)
            s += (1.0 - min(rank, 20) / 22.0) * (0.4 + 2.4 * memory)
        }
        val skips = skipCounts[candidate.videoId] ?: 0
        if (skips >= SKIP_DEMOTE_AFTER) s -= 2.0
        // Discovery lifts what is neither liked nor recently played.
        val isFresh = candidate.videoId !in favIds && candidate.videoId !in historyRank
        s += if (isFresh) tuner.discovery.coerceIn(0f, 1f) * 2.0 else 0.5
        if (moodHints.isNotEmpty()) {
            val genres = genreOf(candidate.artist).map { it.lowercase() }
            if (genres.any { g -> moodHints.any { h -> g.contains(h) } }) s += 1.5
            // A mood word in the title or the artist's name counts a little,
            // for artists whose genres aren't known.
            val hay = "${candidate.title} ${candidate.artist}".lowercase()
            if (moodHints.any { hay.contains(it) }) s += 0.5
        }
        return s
    }

    fun isExcluded(
        candidate: Song,
        bannedIds: Set<String>,
        likeStatuses: Map<String, LikeStatus>,
        skipCounts: Map<String, Int>,
        tuner: FlowTuner,
        genreOf: (String) -> List<String> = { emptyList() },
    ): Boolean {
        if (candidate.videoId in bannedIds) return true
        if (likeStatuses[candidate.videoId] == LikeStatus.DISLIKE) return true
        if ((skipCounts[candidate.videoId] ?: 0) >= SKIP_EXCLUDE_AFTER) return true
        if (tuner.excludedGenres.isNotEmpty()) {
            val genres = genreOf(candidate.artist).map { it.lowercase() }
            if (genres.any { it in tuner.excludedGenres }) return true
        }
        return false
    }

    /** Orders and de-duplicates a local pool into the opening of a mix. No network. */
    fun orderLocalPool(
        pool: List<Song>,
        favIds: Set<String>,
        history: List<Song>,
        skipCounts: Map<String, Int>,
        tuner: FlowTuner,
        mood: FlowMood,
        genreOf: (String) -> List<String> = { emptyList() },
        limit: Int = INITIAL_TRACKS,
        random: Random = Random.Default,
    ): List<Song> {
        val historyRank = history.mapIndexed { i, s -> s.videoId to i }.toMap()
        val hints = mood.genreHints()
        // Hard gates at the slider's ends: full Adventurous means no familiar
        // tracks and full Personal no fresh ones, which a score alone could
        // never promise.
        val discovery = tuner.discovery.coerceIn(0f, 1f)
        val gated = pool.distinctBy { it.videoId }.let { distinct ->
            when {
                discovery >= FRESH_ONLY_ABOVE -> distinct.filter { it.videoId !in favIds && it.videoId !in historyRank }
                discovery <= PERSONAL_ONLY_BELOW -> distinct.filter { it.videoId in favIds || it.videoId in historyRank }
                else -> distinct
            }
        }
        val ranked = gated
            .filterNot { isExcluded(it, emptySet(), emptyMap(), skipCounts, tuner, genreOf) }
            // Shuffled before the sort, so tracks that score the same come in
            // a new order in every mix rather than always the same one.
            .shuffled(random)
            .map { it to score(it, favIds, historyRank, skipCounts, tuner, hints, genreOf) }
            .sortedByDescending { it.second }
            .map { it.first }
        return spreadArtists(ranked, limit)
    }

    /**
     * A whole new mix: the local pool, ordered, then widened with YouTube's
     * radio off a few of its tracks. Falls back to the local pool alone when
     * the radio can't be reached. Full Personal skips the radio altogether
     * and takes the whole mix from likes and history instead.
     */
    suspend fun buildInitialQueue(
        seeds: SeedPool,
        likeStatuses: Map<String, LikeStatus> = emptyMap(),
        bannedIds: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap(),
        config: FlowConfig = FlowConfig(),
        limit: Int = INITIAL_TRACKS,
        genreOf: (String) -> List<String> = { emptyList() },
        radio: suspend (String) -> List<Song> = ::youtubeRadio,
    ): List<Song> {
        val tuner = config.tuner
        val discovery = tuner.discovery.coerceIn(0f, 1f)
        val personalOnly = discovery <= PERSONAL_ONLY_BELOW
        val freshOnly = discovery >= FRESH_ONLY_ABOVE
        val favIds = seeds.favorites.mapTo(HashSet()) { it.videoId }
        val historyRank = seeds.history.mapIndexed { i, s -> s.videoId to i }.toMap()
        val excluded = { song: Song -> isExcluded(song, bannedIds, likeStatuses, skipCounts, tuner, genreOf) }
        // The listener's own tracks: what the radio is seeded from.
        val own = (seeds.favorites + seeds.history).distinctBy { it.videoId }.filterNot(excluded)
        if (own.isEmpty()) {
            // Nothing of the listener's own to start from: a fresh account.
            return tagFlow(seeds.quickPicks.distinctBy { it.videoId }.filterNot(excluded).take(limit))
        }
        val localPool = (own + seeds.quickPicks.filterNot(excluded)).distinctBy { it.videoId }
        val ordered = orderLocalPool(
            pool = localPool,
            favIds = favIds,
            history = seeds.history,
            skipCounts = skipCounts,
            tuner = tuner,
            mood = config.mood,
            genreOf = genreOf,
            limit = if (personalOnly) limit else min(limit, LOCAL_OPENING),
        )
        if (personalOnly) return tagFlow(ordered)
        val expanded = ordered.toMutableList()
        val hints = config.mood.genreHints()
        for (seed in pickRadioSeeds(ordered, own, tuner)) {
            if (expanded.size >= limit) break
            val related = radioOrEmpty(radio, seed.videoId)
                .filterNot(excluded)
                // Full Adventurous keeps familiar tracks out of the radio's share too.
                .filterNot { freshOnly && (it.videoId in favIds || it.videoId in historyRank) }
            val extra = QueueBuilder.extend(expanded, related, min(RADIO_PER_SEED, limit - expanded.size))
            // Scored again, so likes and the mood still order the radio's share.
            val ranked = extra.sortedByDescending { score(it, favIds, historyRank, skipCounts, tuner, hints, genreOf) }
            expanded += ranked.filterNot { c -> expanded.any { QueueBuilder.isSameRecording(it, c) } }
        }
        return tagFlow(expanded.distinctBy { it.videoId }.take(limit))
    }

    /**
     * More for a mix nearing its end: YouTube's radio off its last few tracks,
     * filtered like the rest of Flow and appended. [current] comes back
     * unchanged when nothing new arrives.
     *
     * The Discovery slider's ends hold here as in a new mix: full Personal
     * grows from the likes and plays in [seeds] that aren't in the mix yet and
     * never asks the radio, and full Adventurous leaves those out of what the
     * radio brings.
     */
    suspend fun topUp(
        current: List<Song>,
        seeds: SeedPool = SeedPool(),
        likeStatuses: Map<String, LikeStatus> = emptyMap(),
        bannedIds: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap(),
        config: FlowConfig = FlowConfig(),
        limit: Int = TOPUP_TRACKS,
        genreOf: (String) -> List<String> = { emptyList() },
        radio: suspend (String) -> List<Song> = ::youtubeRadio,
    ): List<Song> {
        val tuner = config.tuner
        val discovery = tuner.discovery.coerceIn(0f, 1f)
        val excluded = { song: Song -> isExcluded(song, bannedIds, likeStatuses, skipCounts, tuner, genreOf) }
        val inMix = current.mapTo(HashSet()) { it.videoId }
        if (discovery <= PERSONAL_ONLY_BELOW) {
            val more = orderLocalPool(
                pool = (seeds.favorites + seeds.history).filterNot { it.videoId in inMix || excluded(it) },
                favIds = seeds.favorites.mapTo(HashSet()) { it.videoId },
                history = seeds.history,
                skipCounts = skipCounts,
                tuner = tuner,
                mood = config.mood,
                genreOf = genreOf,
                limit = limit,
            )
            return current + tagFlow(more)
        }
        val familiar = if (discovery >= FRESH_ONLY_ABOVE) {
            (seeds.favorites + seeds.history).mapTo(HashSet()) { it.videoId }
        } else {
            emptySet()
        }
        val target = current.size + limit
        val out = current.toMutableList()
        for (seed in current.takeLast(3).asReversed()) {
            if (out.size >= target) break
            val related = radioOrEmpty(radio, seed.videoId)
                .filterNot { excluded(it) || it.videoId in familiar }
            val extra = QueueBuilder.extend(out, related, target - out.size)
            out += tagFlow(extra).filter { c -> out.none { it.videoId == c.videoId } }
        }
        return out.distinctBy { it.videoId }
    }

    private suspend fun youtubeRadio(videoId: String): List<Song> =
        YtMusicRepository.radio(videoId).getOrNull().orEmpty()

    private suspend fun radioOrEmpty(radio: suspend (String) -> List<Song>, videoId: String): List<Song> =
        try {
            radio(videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }

    /**
     * Adventurous seeds from what opened the mix; otherwise half from the
     * listener's own tracks ([own]: likes first, then plays). A mix with no
     * opening at all, full Adventurous with no fresh finds at hand, still
     * seeds off the listener's own.
     */
    private fun pickRadioSeeds(
        ordered: List<Song>,
        own: List<Song>,
        tuner: FlowTuner,
    ): List<Song> {
        val picks = if (tuner.discovery > 0.6f) ordered.take(4)
        else (own.take(2) + ordered.take(2)).distinctBy { it.videoId }.take(4)
        return picks.ifEmpty { own.take(4) }
    }

    /**
     * The best-scored tracks in score order, except that no artist plays a
     * third time running: a track that would waits until another artist has
     * come between. Only when one artist is all that is left does it give in.
     */
    private fun spreadArtists(ranked: List<Song>, limit: Int): List<Song> {
        val left = ranked.take(limit * 3).toMutableList()
        val out = ArrayList<Song>(min(limit, left.size))
        while (out.size < limit && left.isNotEmpty()) {
            val run = out.takeLast(2).map { it.artist.lowercase() }
            val blocked = run.size == 2 && run[0] == run[1]
            val next = if (blocked) left.indexOfFirst { it.artist.lowercase() != run[1] }.coerceAtLeast(0) else 0
            out += left.removeAt(next)
        }
        return out
    }

    /**
     * Marks tracks as Flow's, so the player says "Playing from Flow" and that
     * line leads back to the page. Queue entries are left for the queue to
     * assign, as it does for every other list it is handed.
     */
    fun tagFlow(tracks: List<Song>): List<Song> = tracks.map {
        it.copy(
            radioName = FlowRules.FLOW_RADIO_NAME,
            playbackSource = FlowRules.FLOW_RADIO_NAME,
            // Flow is opened from Home, so a link back that can't open the
            // page itself still lands where its card is.
            playbackSourceType = PlaybackSourceType.HOME,
            playbackSourceId = FlowRules.FLOW_BROWSE_ID,
            queueTier = QueueTier.CONTEXT,
            queueEntryId = null,
        )
    }
}

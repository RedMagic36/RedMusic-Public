/*
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris),
 * shared/src/commonMain/kotlin/com/music/bitchord/data/flow/FlowModels.kt.
 * GNU GPL v3, like this project.
 */
package com.music.bitchord.data.flow

/**
 * Flow: an endless mix built from the listener's own signals (likes, history,
 * skips and bans) and fresh recommendations, in the spirit of Deezer's Flow.
 *
 * Plain models, so the rules can be tested without Android.
 */
object FlowRules {
    /** Flow opens once liked tracks and followed artists reach this many together. */
    const val UNLOCK_FAV_TOTAL = 16

    /** Or on this many followed artists alone. */
    const val UNLOCK_ARTIST_COUNT = 10

    /**
     * The "Playing from" label a Flow track carries. A name, like the app's
     * own, so it is not translated.
     */
    const val FLOW_RADIO_NAME = "Flow"

    /** Stands in for a browse id: the Home card and "Playing from" both open Flow by it. */
    const val FLOW_BROWSE_ID = "bitchord:flow"

    /** A track left before this much of it played counts as skipped. */
    const val QUICK_SKIP_MS = 30_000L

    /** Or before this share of it, for a track long enough that 30 seconds is little. */
    const val QUICK_SKIP_FRACTION = 0.4

    fun isUnlocked(favTrackCount: Int, favArtistCount: Int): Boolean =
        (favTrackCount + favArtistCount >= UNLOCK_FAV_TOTAL) ||
            (favArtistCount >= UNLOCK_ARTIST_COUNT)

    /**
     * Whether leaving a track after [playedMs] of its [durationMs] reads as a
     * skip. A duration of zero or less is unknown, and only the time counts.
     */
    fun isQuickSkip(playedMs: Long, durationMs: Long): Boolean =
        playedMs < QUICK_SKIP_MS || (durationMs > 0 && playedMs < durationMs * QUICK_SKIP_FRACTION)
}

/** Narrows Flow to a mood. [FLOW] is the whole unfiltered mix. */
enum class FlowMood {
    FLOW,
    LOVE,
    WORKOUT,
    CHILL,
    SAD,
    FOCUS,
    PARTY,
}

/**
 * The Flow Tuner: two sliders and a set of genres that steer the mix.
 *
 * @param discovery fresh against familiar. 0 is only likes and history; 1 is
 *   only fresh finds (past 0.85 likes and history leave the pool entirely).
 * @param memory recent against all-time. 0 leans on all-time likes; 1 leans
 *   on what has actually been playing lately.
 * @param excludedGenres genres switched off, lowercased: never seeded, and
 *   filtered wherever a candidate's genres are known.
 */
data class FlowTuner(
    val discovery: Float = 0.35f,
    val memory: Float = 0.5f,
    val excludedGenres: Set<String> = emptySet(),
) {
    fun withDiscovery(value: Float) = copy(discovery = value.coerceIn(0f, 1f))
    fun withMemory(value: Float) = copy(memory = value.coerceIn(0f, 1f))
    fun toggleGenre(genre: String, enabled: Boolean): FlowTuner =
        if (enabled) copy(excludedGenres = excludedGenres - genre.lowercase())
        else copy(excludedGenres = excludedGenres + genre.lowercase())

    fun isGenreEnabled(genre: String): Boolean = genre.lowercase() !in excludedGenres
}

data class FlowConfig(
    val mood: FlowMood = FlowMood.FLOW,
    val tuner: FlowTuner = FlowTuner(),
)

data class FlowStatus(
    val unlocked: Boolean,
    val favTrackCount: Int,
    val favArtistCount: Int,
) {
    /** How many more favorites before Flow opens; 0 once it has. */
    val neededMore: Int
        get() = if (unlocked) 0 else maxOf(
            FlowRules.UNLOCK_FAV_TOTAL - (favTrackCount + favArtistCount),
            0,
        )
}

/** The Tuner's genre switches: a subset of the genre names artists are tagged with. */
val FLOW_TUNER_GENRES = listOf(
    "Pop", "Hip-Hop", "Rock", "Electronic", "Dance", "R&B",
    "Latin", "K-Pop", "Country", "Jazz", "Classical", "Metal",
    "Indie", "Folk", "Soul", "Reggae", "Punk", "Blues",
    "Soundtrack", "Ambient",
)

/** Genre words that lift a seed or candidate for a mood. */
fun FlowMood.genreHints(): List<String> = when (this) {
    FlowMood.FLOW -> emptyList()
    FlowMood.LOVE -> listOf("r&b", "soul", "pop", "acoustic")
    FlowMood.WORKOUT -> listOf("hip-hop", "electronic", "dance", "edm", "metal")
    FlowMood.CHILL -> listOf("ambient", "chill", "acoustic", "jazz", "lo-fi")
    FlowMood.SAD -> listOf("acoustic", "indie", "soul", "folk", "piano")
    FlowMood.FOCUS -> listOf("classical", "ambient", "jazz", "lo-fi", "soundtrack")
    FlowMood.PARTY -> listOf("dance", "pop", "latin", "hip-hop", "edm")
}

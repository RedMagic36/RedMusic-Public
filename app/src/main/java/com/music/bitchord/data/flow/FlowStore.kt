/*
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris),
 * app/src/main/java/com/music/bitchord/data/flow/FlowStore.kt.
 * GNU GPL v3, like this project.
 */
package com.music.bitchord.data.flow

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.liked.decodeLikedRows
import com.music.bitchord.data.liked.encodeLikedRows
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/**
 * What Flow keeps between launches: the mood, the Tuner, bans, skips and the
 * mix itself.
 *
 * Its own preferences file, so none of it rides along with a settings export
 * or import. Skips are counts (two demote a track, three keep it out) and
 * bans last until they are lifted on the Flow page. Everything is capped, so
 * the file stays small.
 */
object FlowStore {

    private lateinit var prefs: SharedPreferences

    private const val FILE = "bitchord_flow"
    private const val KEY_MOOD = "flow_mood"
    private const val KEY_DISCOVERY = "flow_discovery"
    private const val KEY_MEMORY = "flow_memory"
    private const val KEY_EXCLUDED_GENRES = "flow_excluded_genres"
    private const val KEY_BANNED = "flow_banned_rows"
    private const val KEY_SKIPS = "flow_skips"
    private const val KEY_SNAPSHOT = "flow_snapshot"
    private const val KEY_BUILT_AT = "flow_built_at"
    private const val KEY_SAVED = "flow_saved"
    private const val KEY_OWNER = "flow_owner"

    private const val MAX_BANNED = 200
    private const val MAX_SKIPS = 300

    /** How many tracks of a mix are kept for the next launch. */
    const val MAX_SNAPSHOT = 200

    /** A kept mix older than this is not restored; the next visit builds a new one. */
    const val FLOW_TTL_MS = 24L * 60 * 60 * 1000

    private val _mood = MutableStateFlow(FlowMood.FLOW)
    val mood: StateFlow<FlowMood> = _mood.asStateFlow()

    private val _tuner = MutableStateFlow(FlowTuner())
    val tuner: StateFlow<FlowTuner> = _tuner.asStateFlow()

    val config: FlowConfig get() = FlowConfig(_mood.value, _tuner.value)

    private val _banned = MutableStateFlow<List<Song>>(emptyList())

    /** Tracks taken out of Flow, the latest first. Rows, so the page can name them. */
    val banned: StateFlow<List<Song>> = _banned.asStateFlow()

    val bannedIds: Set<String> get() = _banned.value.mapTo(HashSet()) { it.videoId }

    private val _skipCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val skipCounts: StateFlow<Map<String, Int>> = _skipCounts.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _mood.value = runCatching { FlowMood.valueOf(prefs.getString(KEY_MOOD, null) ?: FlowMood.FLOW.name) }
            .getOrDefault(FlowMood.FLOW)
        _tuner.value = FlowTuner(
            discovery = prefs.getFloat(KEY_DISCOVERY, FlowTuner().discovery),
            memory = prefs.getFloat(KEY_MEMORY, FlowTuner().memory),
            excludedGenres = prefs.getStringSet(KEY_EXCLUDED_GENRES, emptySet()).orEmpty().toSet(),
        )
        _banned.value = decodeLikedRows(prefs.getString(KEY_BANNED, null).orEmpty()).take(MAX_BANNED)
        _skipCounts.value = decodeFlowSkips(prefs.getString(KEY_SKIPS, null).orEmpty())
    }

    fun setMood(mood: FlowMood) {
        _mood.value = mood
        edit { putString(KEY_MOOD, mood.name) }
    }

    fun setDiscovery(value: Float) {
        _tuner.value = _tuner.value.withDiscovery(value)
        edit { putFloat(KEY_DISCOVERY, _tuner.value.discovery) }
    }

    fun setMemory(value: Float) {
        _tuner.value = _tuner.value.withMemory(value)
        edit { putFloat(KEY_MEMORY, _tuner.value.memory) }
    }

    /** Replaces the switched-off genres in one go, as the Tuner's Apply does. */
    fun setExcludedGenres(genres: Set<String>) {
        _tuner.value = _tuner.value.copy(excludedGenres = genres.mapTo(HashSet()) { it.lowercase() })
        edit { putStringSet(KEY_EXCLUDED_GENRES, _tuner.value.excludedGenres) }
    }

    /** Keeps [song] out of every mix from now on. */
    fun ban(song: Song) {
        if (song.videoId.isBlank()) return
        val row = Song(
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            thumbnailUrl = song.thumbnailUrl,
        )
        val next = (listOf(row) + _banned.value.filterNot { it.videoId == song.videoId }).take(MAX_BANNED)
        _banned.value = next
        edit { putString(KEY_BANNED, encodeLikedRows(next)) }
    }

    fun unban(videoId: String) {
        val next = _banned.value.filterNot { it.videoId == videoId }
        if (next.size == _banned.value.size) return
        _banned.value = next
        edit { putString(KEY_BANNED, encodeLikedRows(next)) }
    }

    /**
     * A Flow track stopped being the one playing. Left early it counts as a
     * skip; played out, or most of the way, it forgives one. A track from
     * anywhere else teaches Flow nothing.
     */
    fun onTrackLeft(song: Song, ended: Boolean, playedMs: Long, durationMs: Long) {
        if (song.playbackSourceId != FlowRules.FLOW_BROWSE_ID || song.videoId.isBlank()) return
        if (!ended && FlowRules.isQuickSkip(playedMs, durationMs)) {
            recordSkip(song.videoId)
        } else {
            recordFullListen(song.videoId)
        }
    }

    private fun recordSkip(videoId: String) {
        if (videoId in bannedIds) return
        _skipCounts.value = withSkip(_skipCounts.value, videoId, MAX_SKIPS)
        edit { putString(KEY_SKIPS, encodeFlowSkips(_skipCounts.value)) }
    }

    private fun recordFullListen(videoId: String) {
        val current = _skipCounts.value
        val next = withListen(current, videoId)
        if (next == current) return
        _skipCounts.value = next
        edit { putString(KEY_SKIPS, encodeFlowSkips(next)) }
    }

    /**
     * Keeps [songs] as [owner]'s mix to restore: when it was first built
     * ([builtAt], which growing it doesn't move) and whether it has been
     * saved as a playlist. One mix is kept, the last listener's.
     */
    fun saveSnapshot(songs: List<Song>, saved: Boolean, owner: String?, builtAt: Long) {
        if (songs.isEmpty()) return
        edit {
            putString(KEY_SNAPSHOT, encodeFlowSnapshot(songs))
            putLong(KEY_BUILT_AT, builtAt)
            putBoolean(KEY_SAVED, saved)
            putString(KEY_OWNER, flowOwnerKey(owner))
        }
    }

    /**
     * [owner]'s kept mix, tagged as Flow's again, or null when there is none:
     * a mix built from another account's likes is not theirs to be shown.
     */
    fun readSnapshot(owner: String?): FlowSnapshot? {
        if (!this::prefs.isInitialized) return null
        if (prefs.getString(KEY_OWNER, null) != flowOwnerKey(owner)) return null
        val songs = decodeFlowSnapshot(prefs.getString(KEY_SNAPSHOT, null).orEmpty())
        if (songs.isEmpty()) return null
        return FlowSnapshot(
            songs = FlowEngine.tagFlow(songs),
            builtAt = prefs.getLong(KEY_BUILT_AT, 0L),
            saved = prefs.getBoolean(KEY_SAVED, false),
        )
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        if (this::prefs.isInitialized) prefs.edit().apply(block).apply()
    }
}

/** A mix as it was kept: its tracks, when it was built, and whether it was saved. */
data class FlowSnapshot(val songs: List<Song>, val builtAt: Long, val saved: Boolean)

/**
 * The kept mix as text, in the same row format as the saved Liked list, so it
 * unit tests on the JVM. Only what a row needs to be drawn and played: the
 * stream is resolved from the id when it plays.
 */
internal fun encodeFlowSnapshot(songs: List<Song>): String =
    encodeLikedRows(songs.take(FlowStore.MAX_SNAPSHOT))

/** Inverse of [encodeFlowSnapshot]. Rows without an id are dropped. */
internal fun decodeFlowSnapshot(text: String): List<Song> = decodeLikedRows(text)

/**
 * One more skip for [videoId]. Past [cap] tracks, the fewest-skipped are
 * forgotten first, oldest first among equals, and never the one just skipped.
 */
internal fun withSkip(counts: Map<String, Int>, videoId: String, cap: Int): Map<String, Int> {
    val next = LinkedHashMap(counts)
    next[videoId] = (next[videoId] ?: 0) + 1
    if (next.size > cap) {
        next.entries.filter { it.key != videoId }
            .sortedBy { it.value }
            .take(next.size - cap)
            .map { it.key }
            .forEach(next::remove)
    }
    return next
}

/** The listener a kept mix belongs to, as something that can be compared but not read back. */
internal fun flowOwnerKey(listener: String?): String =
    MessageDigest.getInstance("SHA-256")
        .digest(listener.orEmpty().toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/** A full listen forgives one skip. */
internal fun withListen(counts: Map<String, Int>, videoId: String): Map<String, Int> {
    val current = counts[videoId] ?: return counts
    return if (current <= 1) counts - videoId else counts + (videoId to current - 1)
}

internal fun encodeFlowSkips(counts: Map<String, Int>): String =
    counts.entries.joinToString(";") { "${it.key}=${it.value}" }

internal fun decodeFlowSkips(text: String): Map<String, Int> {
    if (text.isBlank()) return emptyMap()
    val out = LinkedHashMap<String, Int>()
    text.split(";").forEach { part ->
        val kv = part.split("=")
        if (kv.size != 2 || kv[0].isBlank()) return@forEach
        val count = kv[1].toIntOrNull() ?: return@forEach
        if (count > 0) out[kv[0]] = count
    }
    return out
}

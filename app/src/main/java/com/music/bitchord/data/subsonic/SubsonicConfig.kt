package com.music.bitchord.data.subsonic

import com.music.bitchord.data.mediaserver.ServerScope
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.net.URLEncoder
import java.util.Locale

/**
 * Subsonic music library configuration and mapping: Navidrome, Gonic,
 * Airsonic, Ampache, LMS and every other server that speaks the Subsonic API.
 *
 * Like Jellyfin, the server has read the tags, so tracks arrive with their
 * real title, artist, album, number, length and cover, and play from the
 * original file (`format=raw` turns transcoding off, so a FLAC stays a FLAC).
 * Request shapes after Echo Music (GPL-3.0); see
 * [com.music.bitchord.data.mediaserver.MediaServerAuth].
 */
object SubsonicConfig {

    const val BROWSE_ID = "local:subsonic"

    /** What a track names as its source. */
    const val SOURCE = "Subsonic"

    /** Songs per listing request. */
    const val PAGE_SIZE = 500

    /** Where a listing stops, as a WebDAV listing does. */
    const val MAX_TRACKS = 10_000

    private const val ID_PREFIX = "subsonic:"

    fun normalizeUrl(raw: String): String = ServerScope.normalize(raw)

    fun isConfigured(url: String, username: String): Boolean =
        ServerScope.of(url) != null && username.isNotBlank()

    /** Stable track id, prefixed so it never collides with any other library's. */
    fun idFor(songId: String): String = ID_PREFIX + songId

    fun isSubsonicId(videoId: String): Boolean = videoId.startsWith(ID_PREFIX)

    /** The original file. Bare: the login is added per request. */
    fun streamUrl(baseUrl: String, songId: String): String =
        "${normalizeUrl(baseUrl)}/rest/stream.view?id=${encode(songId)}&format=raw"

    fun coverUrl(baseUrl: String, coverArtId: String): String =
        "${normalizeUrl(baseUrl)}/rest/getCoverArt.view?id=${encode(coverArtId)}&size=600"

    /**
     * The `subsonic-response` of an answer, or the server's own error as a
     * [SubsonicException] carrying its code.
     */
    fun response(body: String): JsonObject {
        val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        val response = root?.get("subsonic-response") as? JsonObject
            ?: throw SubsonicException(0, "Not a Subsonic server")
        if (response.string("status") == "ok") return response
        val error = response["error"] as? JsonObject
        throw SubsonicException(error?.int("code") ?: 0, error?.string("message") ?: "The server reported an error")
    }

    /**
     * A JSON list that may arrive as an object. Older servers that build
     * their JSON from XML send a single song as an object instead of a list
     * of one.
     */
    fun list(element: JsonElement?): List<JsonObject> = when (element) {
        is JsonArray -> element.mapNotNull { it as? JsonObject }
        is JsonObject -> listOf(element)
        else -> emptyList()
    }

    fun songs(element: JsonElement?, baseUrl: String): List<Song> =
        list(element).mapNotNull { songFor(it, baseUrl) }

    /** A song as a [Song], or null for a folder, a video or an entry without an id or a title. */
    fun songFor(song: JsonObject, baseUrl: String): Song? {
        if (song.bool("isDir") == true || song.bool("isVideo") == true) return null
        val id = song.string("id") ?: return null
        val title = song.string("title") ?: return null
        return Song(
            videoId = idFor(id),
            title = title,
            artist = song.string("artist") ?: "Unknown Artist",
            thumbnailUrl = song.string("coverArt")?.let { coverUrl(baseUrl, it) },
            durationText = durationText(song.int("duration")),
            albumName = song.string("album"),
            localUri = streamUrl(baseUrl, id),
            trackNumber = song.int("track")?.takeIf { it > 0 },
            playbackSource = SOURCE,
            playbackSourceType = PlaybackSourceType.BROWSE,
            playbackSourceId = BROWSE_ID,
        )
    }

    /** Subsonic measures in whole seconds; rows show m:ss. */
    fun durationText(seconds: Int?): String? {
        if (seconds == null || seconds <= 0) return null
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
}

/** A Subsonic error: [code] is the API's (40 wrong login, 41 token sign-in refused, 70 not found). */
class SubsonicException(val code: Int, message: String) : java.io.IOException(message)

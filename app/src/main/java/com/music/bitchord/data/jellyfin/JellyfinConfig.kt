package com.music.bitchord.data.jellyfin

import com.music.bitchord.data.mediaserver.ServerScope
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

/**
 * Jellyfin music library configuration and mapping.
 *
 * Unlike a WebDAV folder or an SMB share, a Jellyfin server has read the
 * tags: tracks arrive with their real title, artists, album, number, length
 * and cover. They play from the original file (`static=true`, so a FLAC
 * stays a FLAC) and show in the same Songs / Artists / Albums view as files
 * on the device. Request shapes after Echo Music (GPL-3.0); see
 * [com.music.bitchord.data.mediaserver.MediaServerAuth].
 */
object JellyfinConfig {

    const val BROWSE_ID = "local:jellyfin"

    /** What a track names as its source, as WebDAV tracks say "WebDAV". */
    const val SOURCE = "Jellyfin"

    /** Tracks per listing request. */
    const val PAGE_SIZE = 500

    /** Where a listing stops, as a WebDAV listing does. */
    const val MAX_TRACKS = 10_000

    private const val ID_PREFIX = "jellyfin:"

    fun normalizeUrl(raw: String): String = ServerScope.normalize(raw)

    fun isConfigured(url: String, username: String): Boolean =
        ServerScope.of(url) != null && username.isNotBlank()

    /**
     * Stable track id. Prefixed so it never collides with a YouTube id, a
     * MediaStore URI, a WebDAV or SMB id or a Subsonic one.
     */
    fun idFor(itemId: String): String = ID_PREFIX + itemId

    fun isJellyfinId(videoId: String): Boolean = videoId.startsWith(ID_PREFIX)

    /** The original file, untranscoded. Bare: the token is added per request. */
    fun streamUrl(baseUrl: String, itemId: String): String =
        "${normalizeUrl(baseUrl)}/Audio/${encode(itemId)}/stream?static=true"

    fun imageUrl(baseUrl: String, itemId: String, tag: String?): String = buildString {
        append(normalizeUrl(baseUrl)).append("/Items/").append(encode(itemId))
        append("/Images/Primary?maxHeight=600&quality=90")
        if (!tag.isNullOrBlank()) append("&tag=").append(encode(tag))
    }

    /**
     * The device id this install signs in as. Jellyfin keeps one session per
     * device id and signs the old one out when the same id signs in again, so
     * the id is per install (a fixed one would have every phone signing the
     * others out) and per account (two accounts on one phone keep a session
     * each), as Jellyfin's client guidelines ask.
     */
    fun deviceId(installId: String, username: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$installId|${username.trim().lowercase(Locale.ROOT)}".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** One page of an `/Items` listing: its tracks, how many items it held, and the server's total. */
    data class Page(val songs: List<Song>, val itemCount: Int, val total: Int?)

    fun parsePage(body: String, baseUrl: String): Page {
        val root = Json.parseToJsonElement(body).jsonObject
        val items = root["Items"] as? JsonArray ?: JsonArray(emptyList())
        val songs = items.mapNotNull { item -> (item as? JsonObject)?.let { songFor(it, baseUrl) } }
        return Page(songs, items.size, root.int("TotalRecordCount"))
    }

    /** A track as a [Song], or null for an item without an id or a name. */
    fun songFor(item: JsonObject, baseUrl: String): Song? {
        val id = item.string("Id") ?: return null
        val title = item.string("Name") ?: return null
        val artists = (item["Artists"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        val artist = artists.joinToString(", ").ifBlank { item.string("AlbumArtist").orEmpty() }
        // Most tracks carry no picture of their own; their album's is the cover.
        val ownTag = (item["ImageTags"] as? JsonObject)?.string("Primary")
        val albumId = item.string("AlbumId")
        val albumTag = item.string("AlbumPrimaryImageTag")
        val cover = when {
            ownTag != null -> imageUrl(baseUrl, id, ownTag)
            albumId != null && albumTag != null -> imageUrl(baseUrl, albumId, albumTag)
            else -> null
        }
        return Song(
            videoId = idFor(id),
            title = title,
            artist = artist.ifBlank { "Unknown Artist" },
            thumbnailUrl = cover,
            durationText = durationText(item.long("RunTimeTicks")),
            albumName = item.string("Album"),
            localUri = streamUrl(baseUrl, id),
            trackNumber = item.int("IndexNumber")?.takeIf { it > 0 },
            playbackSource = SOURCE,
            playbackSourceType = PlaybackSourceType.BROWSE,
            playbackSourceId = BROWSE_ID,
        )
    }

    /** Jellyfin measures in ticks of 100 ns; rows show m:ss. */
    fun durationText(ticks: Long?): String? {
        val seconds = (ticks ?: return null) / 10_000_000L
        if (seconds <= 0) return null
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
}

/** A Jellyfin answer that isn't what a working server sends; the message is shown as is. */
class JellyfinException(message: String) : java.io.IOException(message)

package com.music.bitchord.data.subsonic

import com.music.bitchord.data.Cleartext
import com.music.bitchord.data.Http
import com.music.bitchord.data.mediaserver.SubsonicAuth
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * Minimal Subsonic client: `ping` and the whole library, over the shared
 * [Http.client]. Every call is signed here with the login it is given, so a
 * connection test can try details that aren't saved yet; the interceptor in
 * [com.music.bitchord.data.mediaserver.MediaServerAuth] signs the player's
 * and the image loader's requests with the saved one.
 */
object SubsonicClient {

    data class Login(
        val baseUrl: String,
        val username: String,
        val password: String,
        val plainPassword: Boolean = false,
    )

    /** Albums fetched at once when a library has to be walked album by album. */
    private const val ALBUM_FETCHES = 4

    private const val WRONG_LOGIN = 40
    private const val NOT_AUTHORIZED = 50

    /**
     * One API call. A server that turns token sign-in down (error 41) is
     * asked again with the password itself, and [onPlainPassword] hears so
     * the next calls go that way first: Echo Music's fallback, kept.
     */
    fun call(
        login: Login,
        endpoint: String,
        params: Map<String, String> = emptyMap(),
        onPlainPassword: () -> Unit = {},
    ): JsonObject = try {
        request(login, endpoint, params)
    } catch (e: SubsonicException) {
        if (e.code != 41 || login.plainPassword) throw e
        request(login.copy(plainPassword = true), endpoint, params).also { onPlainPassword() }
    }

    private fun request(login: Login, endpoint: String, params: Map<String, String>): JsonObject {
        val base = SubsonicConfig.normalizeUrl(login.baseUrl)
        val builder = "$base/rest/$endpoint.view".toHttpUrl().newBuilder().addQueryParameter("f", "json")
        params.forEach { (name, value) -> builder.addQueryParameter(name, value) }
        val url = SubsonicAuth.sign(builder.build(), login.username, login.password, login.plainPassword)
        Http.client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw SubsonicException(0, "Server answered ${response.code}")
            return SubsonicConfig.response(response.body.string())
        }
    }

    /** Checks an address and login with `ping`. */
    suspend fun testConnection(login: Login): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            checkAddress(login)
            call(login, "ping")
            Unit
        }
    }

    /**
     * Every song on the server, at most [maxTracks]. `search3` for the query
     * `""` lists the whole library on Navidrome and most OpenSubsonic
     * servers, [pageSize] songs a request: Navidrome reads that literal pair
     * of quotes as "everything" and finds nothing for an empty query. A
     * server that answers it with nothing is walked album by album instead,
     * which every Subsonic server can do, only slower.
     */
    suspend fun listSongs(
        login: Login,
        onPlainPassword: () -> Unit = {},
        pageSize: Int = SubsonicConfig.PAGE_SIZE,
        maxTracks: Int = SubsonicConfig.MAX_TRACKS,
    ): List<Song> = withContext(Dispatchers.IO) {
        checkAddress(login)
        var current = login
        val switchToPlain = {
            current = current.copy(plainPassword = true)
            onPlainPassword()
        }
        val base = SubsonicConfig.normalizeUrl(login.baseUrl)
        val songs = LinkedHashMap<String, Song>()
        var offset = 0
        while (songs.size < maxTracks) {
            val response = try {
                call(
                    current,
                    "search3",
                    mapOf(
                        "query" to "\"\"",
                        "artistCount" to "0",
                        "albumCount" to "0",
                        "songCount" to pageSize.toString(),
                        "songOffset" to offset.toString(),
                    ),
                    switchToPlain,
                )
            } catch (e: SubsonicException) {
                // A server that won't take the query at all gets walked
                // instead; a refused login is refused there too, so it stops.
                if (offset == 0 && e.code != WRONG_LOGIN && e.code != NOT_AUTHORIZED) break else throw e
            }
            val page = SubsonicConfig.list((response["searchResult3"] as? JsonObject)?.get("song"))
            page.mapNotNull { SubsonicConfig.songFor(it, base) }.forEach { songs.putIfAbsent(it.videoId, it) }
            if (page.size < pageSize) break
            offset += page.size
        }
        if (songs.isEmpty()) walkAlbums(current, switchToPlain, base, maxTracks, songs)
        songs.values.take(maxTracks)
    }

    private suspend fun walkAlbums(
        login: Login,
        onPlainPassword: () -> Unit,
        base: String,
        maxTracks: Int,
        into: LinkedHashMap<String, Song>,
    ) = coroutineScope {
        var offset = 0
        while (into.size < maxTracks) {
            val response = call(
                login,
                "getAlbumList2",
                mapOf("type" to "alphabeticalByName", "size" to "500", "offset" to offset.toString()),
                onPlainPassword,
            )
            val albums = SubsonicConfig.list((response["albumList2"] as? JsonObject)?.get("album"))
            val ids = albums.mapNotNull { it.string("id") }
            for (batch in ids.chunked(ALBUM_FETCHES)) {
                val tracks = batch.map { id ->
                    async {
                        val album = call(login, "getAlbum", mapOf("id" to id), onPlainPassword)
                        SubsonicConfig.songs((album["album"] as? JsonObject)?.get("song"), base)
                    }
                }.awaitAll()
                tracks.flatten().forEach { into.putIfAbsent(it.videoId, it) }
                if (into.size >= maxTracks) break
            }
            if (albums.size < 500) break
            offset += albums.size
        }
    }

    private fun checkAddress(login: Login) {
        val base = SubsonicConfig.normalizeUrl(login.baseUrl)
        require(SubsonicConfig.isConfigured(base, login.username)) { "Enter the server address and your username" }
        require(!Cleartext.blocked(base)) { Cleartext.MESSAGE }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}

package com.music.bitchord.data.jellyfin

import com.music.bitchord.data.Cleartext
import com.music.bitchord.data.Http
import com.music.bitchord.data.mediaserver.JellyfinAuth
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Minimal Jellyfin client: sign in, sign out, and list the account's tracks,
 * over the shared [Http.client].
 *
 * Sign-ins carry their own `Authorization` header, so the interceptor in
 * [com.music.bitchord.data.mediaserver.MediaServerAuth] leaves them alone;
 * listings go out bare and get the saved session's token from it.
 */
object JellyfinClient {

    data class Session(val userId: String, val token: String)

    private val JSON = "application/json; charset=utf-8".toMediaType()

    /** Jellyfin's `AuthenticateByName`. Blocking; throws with a reason fit to show. */
    fun authenticate(
        baseUrl: String,
        username: String,
        password: String,
        deviceId: String,
        version: String,
    ): Session {
        val base = JellyfinConfig.normalizeUrl(baseUrl)
        require(JellyfinConfig.isConfigured(base, username)) { "Enter the server address and your username" }
        require(!Cleartext.blocked(base)) { Cleartext.MESSAGE }
        val body = buildJsonObject {
            put("Username", username)
            put("Pw", password)
        }.toString().toRequestBody(JSON)
        val request = Request.Builder()
            .url("$base/Users/AuthenticateByName")
            .header("Authorization", JellyfinAuth.header(token = null, deviceId = deviceId, version = version))
            .post(body)
            .build()
        Http.client.newCall(request).execute().use { response ->
            if (response.code == 401) throw JellyfinException("Wrong username or password")
            if (!response.isSuccessful) throw JellyfinException("Server answered ${response.code}")
            val root = runCatching { Json.parseToJsonElement(response.body.string()).jsonObject }.getOrNull()
                ?: throw JellyfinException("Not a Jellyfin server")
            val token = root.string("AccessToken")
            val userId = (root["User"] as? JsonObject)?.string("Id")
            if (token == null || userId == null) throw JellyfinException("Not a Jellyfin server")
            return Session(userId, token)
        }
    }

    /**
     * Checks an address and login without touching the saved session: it
     * signs in under a throwaway device id (signing in under the real one
     * would sign the saved session out) and signs that one straight out again.
     */
    suspend fun testConnection(
        baseUrl: String,
        username: String,
        password: String,
        deviceId: String,
        version: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val testDevice = "$deviceId-test"
            val session = authenticate(baseUrl, username, password, testDevice, version)
            runCatching { logout(baseUrl, session.token, testDevice, version) }
            Unit
        }
    }

    /** Ends a session on the server, which removes it from the dashboard's device list. */
    fun logout(baseUrl: String, token: String, deviceId: String, version: String) {
        val request = Request.Builder()
            .url("${JellyfinConfig.normalizeUrl(baseUrl)}/Sessions/Logout")
            .header("Authorization", JellyfinAuth.header(token, deviceId, version))
            .post(ByteArray(0).toRequestBody(null))
            .build()
        Http.client.newCall(request).execute().close()
    }

    /**
     * Every audio track [userId] can see, in album order, a page at a time.
     * Blocking. The token comes from the interceptor, which also signs in
     * again once if the server has dropped the session.
     */
    fun listSongs(
        baseUrl: String,
        userId: String,
        pageSize: Int = JellyfinConfig.PAGE_SIZE,
        maxTracks: Int = JellyfinConfig.MAX_TRACKS,
    ): List<Song> {
        val base = JellyfinConfig.normalizeUrl(baseUrl)
        require(!Cleartext.blocked(base)) { Cleartext.MESSAGE }
        val songs = ArrayList<Song>()
        var start = 0
        while (songs.size < maxTracks) {
            val limit = minOf(pageSize, maxTracks - songs.size)
            val url = "$base/Items".toHttpUrl().newBuilder()
                .addQueryParameter("userId", userId)
                .addQueryParameter("includeItemTypes", "Audio")
                .addQueryParameter("recursive", "true")
                .addQueryParameter("sortBy", "AlbumArtist,Album,ParentIndexNumber,IndexNumber,SortName")
                .addQueryParameter("sortOrder", "Ascending")
                .addQueryParameter("enableImageTypes", "Primary")
                .addQueryParameter("enableUserData", "false")
                .addQueryParameter("startIndex", start.toString())
                .addQueryParameter("limit", limit.toString())
                .build()
            val page = Http.client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (response.code == 401) {
                    throw JellyfinException("The server turned the saved login down. Check it under Sources.")
                }
                if (!response.isSuccessful) throw JellyfinException("Server answered ${response.code}")
                JellyfinConfig.parsePage(response.body.string(), base)
            }
            songs += page.songs
            start += page.itemCount
            val total = page.total
            if (page.itemCount < limit || (total != null && start >= total)) break
        }
        return if (songs.size > maxTracks) songs.subList(0, maxTracks).toList() else songs
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}

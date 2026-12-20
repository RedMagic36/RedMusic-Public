package com.music.bitchord.data.mediaserver

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Logins for the Jellyfin and Subsonic (Navidrome) libraries, added to each
 * request as it leaves rather than written into the addresses.
 *
 * A track's stream and cover addresses travel wherever a Song goes: the
 * saved queue, history, playlists on the device, the image cache's keys. So
 * they stay bare (`/Audio/{id}/stream?static=true`, `/rest/stream.view?id=…`)
 * and [MediaServerAuth.interceptor] adds Jellyfin's token header or
 * Subsonic's signed query on the way out, only for the configured server:
 * the same scheme, host, port and base path, as the WebDAV login is held to
 * in [com.music.bitchord.data.webdav.WebDavAuth].
 *
 * The request shapes follow Echo Music's cloud clients (GPL-3.0,
 * https://github.com/EchoMusicApp/Echo-Music, cloud/JellyfinApiService.kt
 * and cloud/NavidromeApiService.kt), with two changes. Jellyfin gets its
 * token in the `Authorization` header, because Jellyfin 12 turned off the
 * `api_key` query by default. And each install gets its own Jellyfin device
 * id, because the server keeps one session per id.
 */
object MediaServerAuth {

    /**
     * Signs requests for the configured Jellyfin or Subsonic server and leaves
     * everything else alone. A request that already carries its own login (a
     * sign-in, a connection test with unsaved details) passes through as it is.
     */
    val interceptor: Interceptor = Interceptor { chain ->
        val request = chain.request()
        val url = request.url
        when {
            SubsonicAuth.covers(url) && url.queryParameter("u") == null ->
                chain.proceed(request.newBuilder().url(SubsonicAuth.sign(url)).build())
            JellyfinAuth.covers(url) && request.header("Authorization") == null ->
                proceedJellyfin(chain, request)
            else -> chain.proceed(request)
        }
    }

    /**
     * Sends [request] with the current Jellyfin token, signing in first when
     * there isn't one. A 401 means the server dropped the session (signed out
     * from its dashboard, or the server was reset), so it signs in again once
     * and retries rather than failing every track until the library is opened.
     */
    private fun proceedJellyfin(chain: Interceptor.Chain, request: Request): Response {
        val token = JellyfinAuth.token ?: runCatching { JellyfinAuth.refresh(stale = null) }.getOrNull()
        val response = chain.proceed(request.withJellyfin(token))
        if (response.code != 401 || token == null) return response
        val fresh = runCatching { JellyfinAuth.refresh(stale = token) }.getOrNull()
        if (fresh == null || fresh == token) return response
        response.close()
        return chain.proceed(request.withJellyfin(fresh))
    }

    private fun Request.withJellyfin(token: String?): Request =
        newBuilder().header("Authorization", JellyfinAuth.header(token)).build()
}

/**
 * A configured server's address. A request has to match it (same scheme, so
 * never https downgraded to http, same host and port, under the base path)
 * to be sent with that server's login.
 */
class ServerScope private constructor(
    val scheme: String,
    val host: String,
    val port: Int,
    /** The base path without a trailing slash; "" for a server at the root. */
    val basePath: String,
) {
    fun covers(url: HttpUrl): Boolean {
        if (url.scheme != scheme || url.host != host || url.port != port) return false
        if (basePath.isEmpty()) return true
        val path = url.encodedPath
        return path == basePath || path.startsWith("$basePath/")
    }

    companion object {
        /** The scope of [baseUrl], or null when it isn't a usable http(s) address. */
        fun of(baseUrl: String): ServerScope? {
            val url = normalize(baseUrl).takeIf { it.isNotEmpty() }?.toHttpUrlOrNull() ?: return null
            if (url.host.isBlank()) return null
            return ServerScope(url.scheme, url.host, url.port, url.encodedPath.trimEnd('/'))
        }

        /** `nas:8096/` becomes `https://nas:8096`: https unless it says http, no trailing slash. */
        fun normalize(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }
    }
}

/**
 * The live Jellyfin session for [MediaServerAuth]. Held outside preferences so
 * the network layer never touches storage:
 * [AppSettings][com.music.bitchord.data.settings.AppSettings] publishes here
 * on start and on every change.
 */
object JellyfinAuth {
    /** How this app is listed under the server's Dashboard → Devices. */
    const val CLIENT = "Plonker"
    const val DEVICE = "Android"

    /** After a failed sign-in, requests stop asking again for this long. */
    const val RETRY_AFTER_MS = 30_000L

    @Volatile var scope: ServerScope? = null
        private set
    @Volatile var token: String? = null
        private set
    @Volatile var deviceId: String = ""
        private set
    @Volatile var version: String = ""
        private set

    /**
     * Signs in again with the saved password, publishes the new token through
     * [update] and returns it, or throws with the server's reason. Installed
     * by the app, which holds the password.
     */
    @Volatile var signIn: (() -> String)? = null

    @Volatile private var failure: Exception? = null
    @Volatile private var failedAt = 0L

    fun update(baseUrl: String, token: String?, deviceId: String, version: String) {
        scope = ServerScope.of(baseUrl)
        this.token = token?.takeIf { it.isNotBlank() }
        this.deviceId = deviceId
        this.version = version
        // New details get a fresh attempt, not the last one's refusal.
        failure = null
    }

    fun covers(url: HttpUrl): Boolean = scope?.covers(url) == true

    /**
     * The `Authorization` value Jellyfin documents: the `MediaBrowser` scheme
     * with quoted, URL-encoded fields, and the token last when there is one.
     */
    fun header(
        token: String? = this.token,
        deviceId: String = this.deviceId,
        version: String = this.version,
    ): String = buildString {
        append("MediaBrowser Client=\"").append(encode(CLIENT))
        append("\", Device=\"").append(encode(DEVICE))
        append("\", DeviceId=\"").append(encode(deviceId))
        append("\", Version=\"").append(encode(version)).append('"')
        if (!token.isNullOrBlank()) append(", Token=\"").append(encode(token)).append('"')
    }

    /**
     * A token other than [stale]: the current one when someone else already
     * signed in again after [stale] was refused, otherwise a fresh sign-in.
     * One caller at a time, so a page of covers refused together signs in
     * once. A failed sign-in is remembered for [RETRY_AFTER_MS] and rethrown,
     * so the requests queued behind it don't each try the same login again.
     */
    fun refresh(stale: String?, now: Long = System.currentTimeMillis()): String? = synchronized(this) {
        token?.let { if (it != stale) return it }
        val hook = signIn ?: return null
        failure?.let { if (now - failedAt < RETRY_AFTER_MS) throw it }
        try {
            hook().also { failure = null }
        } catch (e: Exception) {
            failure = e
            failedAt = now
            throw e
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

/**
 * The live Subsonic login for [MediaServerAuth]. Published like
 * [JellyfinAuth]. Subsonic has no sessions: every request carries the
 * username and a fresh salted token in its query.
 */
object SubsonicAuth {
    const val API_VERSION = "1.16.1"
    /** The `c` parameter: how this app is named in the server's logs and Now Playing. */
    const val CLIENT = "Plonker"

    @Volatile var scope: ServerScope? = null
        private set
    @Volatile var username: String = ""
        private set
    @Volatile var password: String = ""
        private set

    /**
     * Set when the server turned token sign-in down (error 41: LDAP and other
     * servers that never see the password). The password then goes along
     * hex-encoded instead, which is Subsonic's own fallback.
     */
    @Volatile var plainPassword: Boolean = false
        private set

    private val random = SecureRandom()

    fun update(baseUrl: String, username: String, password: String, plainPassword: Boolean) {
        scope = ServerScope.of(baseUrl)
        this.username = username
        this.password = password
        this.plainPassword = plainPassword
    }

    /** Only the server's API (`/rest/` under its base path), never another page on that host. */
    fun covers(url: HttpUrl): Boolean {
        val scope = scope ?: return false
        return scope.covers(url) && url.encodedPath.startsWith("${scope.basePath}/rest/")
    }

    /** [url] with Subsonic's sign-in parameters, replacing any it already had. */
    fun sign(
        url: HttpUrl,
        username: String = this.username,
        password: String = this.password,
        plain: Boolean = plainPassword,
        salt: String = newSalt(),
    ): HttpUrl {
        val builder = url.newBuilder()
        for (name in SIGNED) builder.removeAllQueryParameters(name)
        builder.addQueryParameter("u", username)
        if (plain) {
            builder.addQueryParameter("p", "enc:" + hex(password.toByteArray(Charsets.UTF_8)))
        } else {
            builder.addQueryParameter("t", token(password, salt))
            builder.addQueryParameter("s", salt)
        }
        builder.addQueryParameter("v", API_VERSION)
        builder.addQueryParameter("c", CLIENT)
        return builder.build()
    }

    /** Subsonic's token: md5(password + salt), lower-case hex. */
    fun token(password: String, salt: String): String =
        hex(MessageDigest.getInstance("MD5").digest((password + salt).toByteArray(Charsets.UTF_8)))

    fun newSalt(): String = hex(ByteArray(8).also(random::nextBytes))

    private val SIGNED = listOf("u", "t", "s", "p", "v", "c")

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}

package com.music.bitchord.data.sources

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Monochrome's quick check. Monochrome's own servers stream only to a session,
 * which its API hands out for the token of a Cloudflare check run on
 * monochrome.st itself. Plonker runs that page in a WebView ([WebCheckRunner]):
 * out of sight while Cloudflare passes it by itself, and as a small card asking
 * for a tap when it doesn't.
 *
 * A session with time left is used straight away, and renewed alongside when
 * it nears its end. With none, a song waits a few seconds for the check. A
 * check that didn't pass rests longer each time, so a phone nobody is looking
 * at doesn't open the page for every song.
 *
 * Every request names Plonker and its version rather than borrowing a
 * browser's, which Monochrome has asked of the apps that use it.
 * (Ported from Mochy-Music, github.com/realidkroo/Mochy-Music, GPL-3.0.)
 */
object MonochromeSession {
    private const val TAG = "BitChord"
    private const val CHECK_URL = "https://monochrome.st/challenge"
    private const val TURNSTILE_FIELD = "cf-turnstile-response"
    private const val SESSION_URL = "https://conductor.monochrome.st/session"
    private const val PREFS = "bitchord_monochrome"
    private const val KEY_SESSION = "session"
    private const val KEY_EXPIRES = "session_expires"

    /** What a request says when it gave up for want of a passed check. */
    const val NOT_PASSED = "Monochrome's quick check hasn't passed yet"

    /** The hosts Monochrome's own site adds the session to. Mirrors run by other people don't ask for it. */
    private val SESSION_HOSTS = setOf(
        "conductor.monochrome.st",
        "apiv2.monochrome.st",
        "apiv2n2.monochrome.st",
        "search-api.monochrome.st",
        "tracks.monochrome.st",
        "senl.monochrome.st",
    )

    /** Renewed this long before it runs out, as Monochrome's site does, so a song never starts on one about to end. */
    private const val RENEW_AHEAD_S = 30L * 60

    /** No session in the answer means none is needed for a while, and one without an end gets the same while. */
    private const val NO_SESSION_S = 40L * 60

    /** How long a song waits for a first check, inside the Hi-Res lookup's own budget. */
    private const val CHECK_WAIT_MS = 8_000L

    /** How long a check that didn't pass rests before the next one, by how many in a row didn't. */
    private val CHECK_REST_MS = longArrayOf(0L, 60_000L, 5 * 60_000L, 15 * 60_000L)

    /** A session as Monochrome's API gave it: blank when none is needed, and its end in unix seconds. */
    internal data class Session(val value: String, val expiresAt: Long)

    @Volatile
    private var session: Session? = null

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var appContext: Context? = null

    private val lock = Any()
    private var checking: Deferred<Session?>? = null
    private var failedChecks = 0
    private var lastFailedAt = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** What Plonker calls itself to Monochrome: its own name and version, never a browser's. */
    val userAgent: String by lazy { "Plonker/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})" }

    fun init(context: Context) {
        appContext = context.applicationContext
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = stored
        session = readSession(stored)
    }

    /** Whether [url] is on one of Monochrome's own hosts, which want a session. */
    fun gates(url: String): Boolean = url.toHttpUrlOrNull()?.host in SESSION_HOSTS

    /** [url] with [value] as Monochrome's `s` parameter. Unchanged when [value] is blank: none is needed. */
    fun withSession(url: String, value: String?): String =
        if (value.isNullOrEmpty()) {
            url
        } else {
            "$url${if ('?' in url) '&' else '?'}s=${java.net.URLEncoder.encode(value, "UTF-8")}"
        }

    /** The session held now, without waiting; null when there is none. One near its end is renewed alongside. */
    fun current(): String? {
        val held = liveSession() ?: return null
        if (held.expiresAt - RENEW_AHEAD_S <= nowSeconds()) startCheck()
        return held.value
    }

    /**
     * A session to stream with, waiting up to [CHECK_WAIT_MS] for a check when
     * none is held. Null when no check has passed yet: the card may still be
     * waiting for a tap, and the next song asks again.
     */
    suspend fun fresh(): String? {
        current()?.let { return it }
        val running = startCheck() ?: return null
        return withTimeoutOrNull(CHECK_WAIT_MS) { running.await() }?.value
    }

    /** Monochrome turned the session down: drop it, so the next request runs the check again. */
    fun forget() {
        session = null
        prefs?.edit()?.remove(KEY_SESSION)?.remove(KEY_EXPIRES)?.apply()
    }

    /** One check for every request that asks at once, and none while a failed one rests. */
    private fun startCheck(): Deferred<Session?>? = synchronized(lock) {
        checking?.takeIf { it.isActive }?.let { return it }
        val rest = CHECK_REST_MS[failedChecks.coerceAtMost(CHECK_REST_MS.lastIndex)]
        if (System.currentTimeMillis() - lastFailedAt < rest) return null
        val context = appContext ?: return null
        val job = scope.async {
            val fresh = runCatching { newSession(context) }.getOrNull()
            synchronized(lock) {
                if (fresh != null) {
                    failedChecks = 0
                } else {
                    failedChecks++
                    lastFailedAt = System.currentTimeMillis()
                }
            }
            fresh
        }
        checking = job
        job
    }

    /** Cloudflare's check runs on Monochrome's own page, and its token is traded for a session at Monochrome's API. */
    private suspend fun newSession(context: Context): Session? {
        val token = WebCheckRunner.run(
            context,
            WebCheckRunner.Check(
                url = CHECK_URL,
                tokenField = TURNSTILE_FIELD,
                site = "Monochrome",
                userAgentSuffix = "Plonker/${BuildConfig.VERSION_NAME}",
            ),
        ) ?: return null
        val body = buildJsonObject { put("token", token) }.toString()
        val request = Request.Builder().url(SESSION_URL)
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val text = try {
            Http.client.newCall(request).execute().use { response ->
                val rawBody = runCatching { response.body.string() }.getOrNull()
                if (response.code == 429) {
                    val waitS = HiResMonochromeBackend.parseRetryAfterSeconds(
                        response.header("Retry-After"),
                        rawBody,
                    )
                    HiResMonochromeBackend.recordRateLimit(HiResMonochromeBackend.BASE, waitS)
                    TrackLog.w(TAG, "Monochrome asked to slow down on session check (${waitS}s)")
                    return null
                }
                if (!response.isSuccessful) {
                    TrackLog.w(TAG, "Monochrome turned the quick check down (HTTP ${response.code})")
                    return null
                }
                rawBody.orEmpty()
            }
        } catch (e: IOException) {
            TrackLog.w(TAG, "Monochrome's session could not be fetched: ${e.message}")
            return null
        }
        val fresh = parseSession(text, nowSeconds()) ?: return null
        session = fresh
        prefs?.edit()?.putString(KEY_SESSION, fresh.value)?.putLong(KEY_EXPIRES, fresh.expiresAt)?.apply()
        return fresh
    }

    /**
     * Monochrome's answer to a passed check, as its own site reads it: a session
     * and when it ends. No session back means none is needed for a while, and
     * one without an end, or an end already past, gets that same while.
     */
    internal fun parseSession(text: String, now: Long): Session? {
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val value = (root["session"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val expires = (root["expires"] as? JsonPrimitive)?.longOrNull
        val expiresAt = expires?.takeIf { value.isNotEmpty() && it > now } ?: (now + NO_SESSION_S)
        return Session(value, expiresAt)
    }

    private fun readSession(stored: SharedPreferences): Session? {
        val value = stored.getString(KEY_SESSION, null) ?: return null
        val expiresAt = stored.getLong(KEY_EXPIRES, 0L).takeIf { it > 0 } ?: return null
        return Session(value, expiresAt)
    }

    private fun liveSession(): Session? = session?.takeIf { it.expiresAt > nowSeconds() }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000
}

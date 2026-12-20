package com.music.bitchord.data.tidal

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request

/**
 * The pool of hifi-api instances behind the Tidal Hi-Fi source: the
 * primary URL first, then live community instances.
 *
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris, GNU GPL v3).
 * Instances are volunteers' servers and rotate regularly, so nothing here is
 * trusted until probed from this device: [endpoints] health-checks on a
 * cached pass and the source walks whatever answered.
 */
object TidalInstances {

    private const val TAG = "BitChord"

    /** Curated list, refreshed without an app release. */
    const val REMOTE_URL =
        "https://raw.githubusercontent.com/OreoMuncher45/BitChord/main/tidal-instances.json"

    @Serializable
    data class Entry(val url: String, val label: String = "", val verified: Boolean = false)

    @Serializable
    private data class RemoteList(val instances: List<Entry> = emptyList())

    /** Bundled fallback endpoints for Tracks and hifi-api v2 protocols. */
    val BUNDLED = listOf(
        Entry("https://tracks.monochrome.st", "Monochrome Tracks", verified = true),
        Entry("https://api.monochrome.tf", "Monochrome (official)"),
        Entry("https://wolf.qqdl.site", "Lucida / QQDL"),
        Entry("https://maus.qqdl.site", "Lucida / QQDL"),
        Entry("https://vogel.qqdl.site", "Lucida / QQDL"),
        Entry("https://katze.qqdl.site", "Lucida / QQDL"),
        Entry("https://hund.qqdl.site", "Lucida / QQDL"),
        Entry("https://tidal.kinoplus.online", "Kinoplus"),
    )

    private const val FILE = "bitchord_tidal"
    private const val KEY_PUBLIC_JSON = "tidal_public_json"
    private const val KEY_LAST_FETCH = "tidal_last_fetch"
    private const val KEY_AUTO_UPDATE = "tidal_auto_update"

    private const val FETCH_INTERVAL_MS = 24 * 60 * 60 * 1000L
    private const val HEALTH_TTL_MS = 30 * 60 * 1000L

    private lateinit var prefs: SharedPreferences

    private val json = Json { ignoreUnknownKeys = true }

    private val _autoUpdate = MutableStateFlow(true)
    val autoUpdate: StateFlow<Boolean> = _autoUpdate.asStateFlow()

    /** Last known reachability per instance URL; null means never probed. */
    private val _health = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val health: StateFlow<Map<String, Boolean>> = _health.asStateFlow()

    private var healthAt = 0L
    private val lock = Any()

    /** Test hook: overrides the candidate pool when non-null. */
    internal var endpointsOverride: List<Entry>? = null

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _autoUpdate.value = prefs.getBoolean(KEY_AUTO_UPDATE, true)
    }

    fun setAutoUpdate(value: Boolean) {
        _autoUpdate.value = value
        if (this::prefs.isInitialized) prefs.edit().putBoolean(KEY_AUTO_UPDATE, value).apply()
    }

    @Synchronized
    internal fun resetForTests() {
        endpointsOverride = null
        synchronized(lock) {
            _health.value = emptyMap()
            healthAt = 0L
        }
    }

    /** The public pool: fetched list when fresh, else the bundled candidates. */
    fun public(): List<Entry> {
        endpointsOverride?.let { return it }
        if (!this::prefs.isInitialized) return BUNDLED
        val raw = prefs.getString(KEY_PUBLIC_JSON, null) ?: return BUNDLED
        return runCatching { json.decodeFromString(RemoteList.serializer(), raw).instances }
            .getOrNull()?.takeIf { it.isNotEmpty() } ?: BUNDLED
    }

    /** Refreshes the public pool from [REMOTE_URL]; keeps the old list on any failure. */
    suspend fun refresh(force: Boolean = false): List<Entry> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && now - lastFetch() < FETCH_INTERVAL_MS) return@withContext public()
        if (!_autoUpdate.value) return@withContext public()
        val fetched = runCatching { fetchRemote() }.getOrNull()
        if (fetched.isNullOrEmpty()) {
            TrackLog.d(TAG, "tidal instance list refresh failed, keeping ${public().size} known")
            return@withContext public()
        }
        val ready = this@TidalInstances::prefs.isInitialized
        synchronized(lock) {
            if (ready) {
                prefs.edit()
                    .putString(KEY_PUBLIC_JSON, json.encodeToString(RemoteList.serializer(), RemoteList(fetched)))
                    .putLong(KEY_LAST_FETCH, now)
                    .apply()
            }
        }
        TrackLog.d(TAG, "tidal instance list refreshed: ${fetched.size} entries")
        fetched
    }

    private fun buildPool(primaryRaw: String): List<String> {
        val primary = TidalApi.normalize(primaryRaw)
        return (listOfNotNull(primary) + public().mapNotNull { TidalApi.normalize(it.url) }).distinct()
    }

    /**
     * Endpoints to try, in order: the primary URL first, then the public
     * pool minus the primary. Unreachable instances are filtered by a cached
     * health pass so a dead volunteer doesn't cost a timeout per track.
     */
    suspend fun endpoints(primaryRaw: String): List<String> {
        val pool = buildPool(primaryRaw)
        if (pool.size <= 1) return pool
        return probeAll(pool).filter { it.second }.map { it.first }
            .takeIf { it.isNotEmpty() } ?: pool
    }

    /**
     * Probes [primaryRaw] and its failover pool in parallel and returns the
     * first live endpoint, or null when every candidate is unreachable.
     */
    suspend fun firstLiveEndpoint(primaryRaw: String): String? {
        val pool = buildPool(primaryRaw)
        if (pool.isEmpty()) return null
        return probeAll(pool).firstOrNull { it.second }?.first
    }

    private suspend fun probeAll(urls: List<String>): List<Pair<String, Boolean>> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            synchronized(lock) {
                if (now - healthAt < HEALTH_TTL_MS && _health.value.keys.containsAll(urls)) {
                    return@withContext urls.map { it to (_health.value[it] ?: false) }
                }
            }
            val results = urls.map { url ->
                async {
                    val ok = runCatching { TidalApi.isLive(url) }.getOrDefault(false)
                    url to ok
                }
            }.awaitAll()
            synchronized(lock) {
                _health.value = _health.value + results.toMap()
                healthAt = now
            }
            TrackLog.d(TAG, "tidal health: ${results.count { it.second }} of ${results.size} instances live")
            results
        }

    private fun lastFetch(): Long =
        if (this::prefs.isInitialized) prefs.getLong(KEY_LAST_FETCH, 0L) else 0L

    private fun fetchRemote(): List<Entry> {
        val request = Request.Builder().url(REMOTE_URL)
            .header("Accept", "application/json")
            .build()
        Http.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body.string()
            if (body.isBlank()) error("empty list")
            return json.decodeFromString(RemoteList.serializer(), body).instances
                .filter { it.url.isNotBlank() }
        }
    }
}

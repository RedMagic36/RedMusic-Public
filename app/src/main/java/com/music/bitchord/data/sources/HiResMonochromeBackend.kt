package com.music.bitchord.data.sources

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import java.io.IOException
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max

/**
 * Direct-FLAC backend owned by the Hi-Res source — not a source itself.
 *
 * Speaks Monochrome's Conductor v2 API (`conductor.monochrome.st`: `/catalog/search/tracks`,
 * `/v2/play/{id}`, `/v2/report/{rid}`) alongside legacy Streamer mirrors (`/search/tracks`,
 * `/track/{id}`) for custom user-added hosts. No [SourceKind], no registry row, no UI:
 * the Hi-Res source is the only caller.
 *
 * Search and stream state live here rather than on the source instance:
 * instances are rebuilt when configs change, and an instance memo would
 * strand every search row it minted the moment the registry rebuilds.
 */
object HiResMonochromeBackend {

    const val BASE = "https://conductor.monochrome.st"
    /** The host files resolve under — the key stream refusals are recorded by. */
    const val BASE_HOST = "conductor.monochrome.st"
    private const val TAG = "BitChord"
    private const val PACK_PREFIX = "m:"

    internal enum class Kind { CONDUCTOR, STREAMER }

    /** Hosts that serve this API by default. */
    val DEFAULT_INSTANCES = listOf(BASE)

    /**
     * Host families known not to speak this API. Dropped from saved lists too,
     * because the mirror editor used to pre-fill and save them.
     */
    private val INCOMPATIBLE_HOSTS = listOf("monochrome.tf", "lossless.wtf")

    @Volatile
    private var activeBase: String = BASE

    /** Test hook: point the backend at a MockWebServer; reset after each case. */
    internal var baseOverride: String? = null

    /** Test hook: several hosts, in order, standing in for the saved and built-in ones. */
    internal var basesOverride: List<String>? = null

    /** Test hook: the clock the failure memories below read. */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    /**
     * Saved mirrors as usable base URLs: trimmed, given `https://` when typed
     * bare, checked as URLs, with known-incompatible hosts and duplicates
     * dropped. A malformed entry would otherwise throw out of the request
     * builder partway through a walk and end it.
     */
    fun normalizeServers(raw: List<String>): List<String> = raw.asSequence()
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotEmpty() }
        .map { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
        .mapNotNull { url -> url.toHttpUrlOrNull()?.let { url to it.host } }
        .filterNot { (_, host) -> INCOMPATIBLE_HOSTS.any { host == it || host.endsWith(".$it") } }
        .map { it.first }
        .distinct()
        .toList()

    fun getCandidateBases(): List<String> {
        val known = basesOverride?.map { it.trimEnd('/') }
            ?: baseOverride?.let { listOf(it.trimEnd('/')) }
            ?: (normalizeServers(com.music.bitchord.data.settings.AppSettings.monochromeServers.value) + DEFAULT_INSTANCES)
        // A host that has left the list (removed in the editor, or filtered
        // as incompatible) must not stay first just because it once answered.
        val active = activeBase.takeIf { it in known }
            ?: (if (BASE in known) BASE else known.first()).also { activeBase = it }
        val ordered = (listOf(active) + known).distinct()
        // A host that failed lately waits its turn — unless every host has,
        // and then all of them are tried, since one of them is all there is.
        return ordered.filterNot(::isDown).ifEmpty { ordered }
    }

    // ── What failed lately ────────────────────────────────────────────
    // Two in-process memories. A host that failed is passed over for a while,
    // so a dead mirror costs one track its timeout rather than every track.
    // A file a host refused — not there, not a FLAC, under the lossless floor
    // — is not asked for again on that host for a while, so the resolver's
    // walk across rows, and every replay of the track, skip it at once.

    /** How long a host that failed is passed over. */
    private const val DOWN_RETRY_MS = 10L * 60 * 1000

    /** How long a file a host refused stays refused there. */
    private const val MISS_MEMORY_MS = 30L * 60 * 1000

    private const val MAX_PLAY_ATTEMPTS = 3
    private const val DEFAULT_RETRY_AFTER_S = 5L
    private const val MAX_RETRY_AFTER_S = 300L

    private val downSince = ConcurrentHashMap<String, Long>()
    private val rateLimitedUntil = ConcurrentHashMap<String, Long>()
    private val hostKinds = ConcurrentHashMap<String, Kind>()
    private val reportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Playback reports fire off the critical path; tests can swap this to run inline. */
    internal var runReport: (() -> Unit) -> Unit = { block ->
        reportScope.launch { block() }
    }

    private val misses = Collections.synchronizedMap(
        object : LinkedHashMap<String, Long>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Long>) = size > 256
        },
    )

    private fun markDown(base: String, reason: String?) {
        if (downSince.put(base, clock()) == null) {
            TrackLog.d(TAG, "  ✗ hires direct passing over $base for ${DOWN_RETRY_MS / 60_000} min: $reason")
        }
    }

    private fun clearDown(base: String) {
        downSince.remove(base)
    }

    internal fun parseRetryAfterSeconds(header: String?, body: String?): Long {
        val fromHeader = header?.trim()?.toLongOrNull()
        val fromBody = if (fromHeader == null && !body.isNullOrBlank()) {
            runCatching { json.parseToJsonElement(body) as? JsonObject }
                .getOrNull()
                ?.let { (it["retryAfter"] as? JsonPrimitive)?.longOrNull }
        } else null
        return (fromHeader ?: fromBody ?: DEFAULT_RETRY_AFTER_S).coerceIn(1L, MAX_RETRY_AFTER_S)
    }

    internal fun recordRateLimit(base: String, waitSeconds: Long) {
        val until = clock() + waitSeconds.coerceIn(1L, MAX_RETRY_AFTER_S) * 1000L
        rateLimitedUntil.merge(base, until, ::maxOf)
    }

    internal fun rateLimitRemainingS(base: String): Long {
        val until = rateLimitedUntil[base] ?: return 0L
        val leftMs = until - clock()
        if (leftMs <= 0L) {
            rateLimitedUntil.remove(base, until)
            return 0L
        }
        return (leftMs + 999L) / 1000L
    }

    internal fun setHostKindForTests(base: String, kind: Kind) {
        hostKinds[base.trimEnd('/')] = kind
    }

    /** Whether [base] failed within the last [DOWN_RETRY_MS]. */
    internal fun isDown(base: String): Boolean {
        val at = downSince[base] ?: return false
        return clock() - at < DOWN_RETRY_MS
    }

    private fun isKnownMiss(base: String, id: String): Boolean {
        val key = "$base|$id"
        val at = misses[key] ?: return false
        if (clock() - at < MISS_MEMORY_MS) return true
        misses.remove(key)
        return false
    }

    private fun markMiss(base: String, id: String) {
        misses["$base|$id"] = clock()
    }

    /** 5xx backoff: one unreachable origin is routinely gone on retry. */
    private val RETRY_DELAYS_MS = listOf(500L, 1_000L)

    /**
     * Total time a walk across hosts may take, checked between hosts and
     * before each retry (a single call is bounded by the client's own
     * timeout). Under [com.music.bitchord.playback.DirectSourceGate.LOOKUP_TIMEOUT_MS],
     * so a walk that finds nothing still ends before playback gives up on it.
     */
    private const val RESOLVE_BUDGET_MS = 12_000L
    private const val SEARCH_BUDGET_MS = 10_000L

    /** `fLaC` (4) + metadata block header (4) + STREAMINFO (34). */
    private const val HEADER_PROBE_BYTES = 42

    /**
     * How far into a file the probe will download to step over an ID3 tag on
     * a server that ignores `Range`. A tag with embedded art runs to a few
     * hundred KB; past this it is not worth fetching to read 42 bytes.
     */
    private const val MAX_ID3_SKIP_BYTES = 2L * 1024 * 1024

    /**
     * Uncompressed stereo PCM floors: a FLAC never averages above the PCM it
     * encodes, so a file past the first cannot be 16/44.1 and one past the
     * second cannot be 44.1kHz at all.
     */
    const val CD_PCM_BITRATE = 1_411_200
    const val HIRES_PCM_BITRATE = 2_116_800

    /** Below this a "FLAC" is a transcode in a lossless container: refuse it. */
    const val MIN_GENUINE_KBPS = 300

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    private val client: OkHttpClient by lazy {
        Http.client.newBuilder()
            .callTimeout(8, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    @Serializable
    data class SearchResponse(
        /**
         * Null when the key is missing: a 200 that is not this catalogue, such
         * as another API's JSON. Read as an empty result, it used to end a
         * walk and make that host the active one.
         */
        @SerialName("tracks") val tracks: List<MonoTrack>? = null,
    )

    /**
     * The catalogue quotes large ids (`"id":"154032361934163968"`) while
     * older rows arrive bare (`"id":777`): one shape per era, both live.
     * A strict `Long` parses the second and throws on the first, which is
     * how the whole direct catalogue read empty in production while every
     * unit test — all written with bare ids — stayed green. The sibling
     * client for this host family ([TidalApi][com.music.bitchord.data.tidal.TidalApi])
     * reads ids as strings for the same reason; this matches it.
     */
    private object FlexibleId : KSerializer<String> {
        override val descriptor: SerialDescriptor =
            PrimitiveSerialDescriptor("FlexibleId", PrimitiveKind.STRING)

        override fun deserialize(decoder: Decoder): String {
            val element = (decoder as? JsonDecoder)?.decodeJsonElement()
            return (element as? JsonPrimitive)?.content.orEmpty()
        }

        override fun serialize(encoder: Encoder, value: String) {
            encoder.encodeString(value)
        }
    }

    @Serializable
    data class MonoArtist(
        @SerialName("name") val name: String? = null,
        @SerialName("displayName") val displayName: String? = null,
    )

    @Serializable
    data class MonoTrack(
        @SerialName("id") @Serializable(with = FlexibleId::class) val id: String = "",
        @SerialName("trackId") @Serializable(with = FlexibleId::class) val fallbackTrackId: String = "",
        @SerialName("title") val title: String = "",
        @SerialName("artistNames") val artistNames: List<String> = emptyList(),
        @SerialName("artists") val artists: List<MonoArtist> = emptyList(),
        /** Usually milliseconds; normalized rather than trusted. */
        @SerialName("duration") val durationMs: Long? = null,
        @SerialName("artwork") val artwork: String? = null,
        @SerialName("albumTitle") val albumTitle: String? = null,
        @SerialName("releaseTitle") val releaseTitle: String? = null,
        @SerialName("isrc") val isrc: String? = null,
        @SerialName("explicit") val explicit: Boolean? = null,
        /** A catalogue entry with no file behind it. */
        @SerialName("playable") val playable: Boolean? = null,
    ) {
        val resolvedId: String
            get() = id.ifBlank { fallbackTrackId }
        val resolvedArtists: List<String>
            get() = artistNames.mapNotNull { it.takeIf(String::isNotBlank) }
                .ifEmpty { artists.mapNotNull { (it.displayName ?: it.name)?.takeIf(String::isNotBlank) } }
                .distinct()
        val credits: String
            get() = resolvedArtists.joinToString(", ").ifBlank { "Unknown artist" }
        val album: String?
            get() = albumTitle?.takeIf { it.isNotBlank() }
                ?: releaseTitle?.takeIf { it.isNotBlank() }
    }

    /**
     * What a Hi-Res search row needs later at queue time, by its packed id.
     *
     * [alternates] are the ids of other releases of the same recording from
     * the same search answer ([sameRecording]), tried when this row's own
     * file is refused.
     */
    data class Origin(val id: String, val durationMs: Long?, val alternates: List<String> = emptyList())

    private val origins = Collections.synchronizedMap(
        object : LinkedHashMap<String, Origin>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Origin>) = size > 128
        },
    )

    fun packId(id: String): String = "$PACK_PREFIX$id"

    fun memoizeOrigin(packed: String, origin: Origin) {
        origins[packed] = origin
    }

    fun originOf(packed: String): Origin? {
        origins[packed]?.let { return it }
        if (packed.startsWith(PACK_PREFIX)) {
            val id = packed.removePrefix(PACK_PREFIX)
            if (id.isNotBlank()) {
                return Origin(id, durationMs = null)
            }
        }
        return null
    }

    internal fun clearOrigins() {
        origins.clear()
    }

    internal fun resetForTests() {
        baseOverride = null
        basesOverride = null
        clock = { System.currentTimeMillis() }
        runReport = { block -> reportScope.launch { block() } }
        activeBase = BASE
        origins.clear()
        downSince.clear()
        rateLimitedUntil.clear()
        hostKinds.clear()
        misses.clear()
    }

    /** A verified file: its URL, measured bitrate, and implied resolution. */
    data class ResolvedFile(
        val url: String,
        val kbps: Int,
        val bitDepth: Int,
        val sampleRateHz: Int,
    )

    data class FlacInfo(val bitDepth: Int, val sampleRateHz: Int)

    /**
     * STREAMINFO as the file states it, or null when [bytes] do not open a
     * FLAC: no `fLaC` marker, a first metadata block that is not STREAMINFO,
     * too few bytes to reach the figures, or figures no encoder writes.
     *
     * Null is a verdict, not "unknown": the resolver refuses a file this
     * cannot read. It used to answer a short header with an invented
     * 16/44.1, and an unreadable one with nothing that anyone checked, so an
     * HTML page from a host that answers every path went through as a FLAC.
     */
    fun parseFlacStreamInfo(bytes: ByteArray): FlacInfo? {
        if (bytes.size < 22) return null
        if (bytes[0] != 0x66.toByte() || bytes[1] != 0x4C.toByte() ||
            bytes[2] != 0x61.toByte() || bytes[3] != 0x43.toByte()) {
            return null
        }
        // Block type in the low seven bits of byte 4; STREAMINFO is type 0
        // and the format requires it first.
        if ((bytes[4].toInt() and 0x7F) != 0) return null
        val b18 = bytes[18].toInt() and 0xFF
        val b19 = bytes[19].toInt() and 0xFF
        val b20 = bytes[20].toInt() and 0xFF
        val b21 = bytes[21].toInt() and 0xFF

        val sampleRate = (b18 shl 12) or (b19 shl 4) or (b20 shr 4)
        val bitsPerSample = (((b20 and 0x01) shl 4) or (b21 shr 4)) + 1

        if (sampleRate !in 8_000..768_000 || bitsPerSample !in 4..32) return null
        return FlacInfo(bitsPerSample, sampleRate)
    }

    /**
     * Where the audio starts behind a leading ID3v2 tag, or null when there is
     * none: a ten-byte header, a 28-bit syncsafe size, and ten more bytes when
     * the footer flag is set.
     */
    internal fun id3TagLength(bytes: ByteArray): Long? {
        if (bytes.size < 10) return null
        if (bytes[0] != 'I'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()) {
            return null
        }
        val sizeBytes = (6..9).map { bytes[it].toInt() and 0xFF }
        if (sizeBytes.any { (it and 0x80) != 0 }) return null
        val size = sizeBytes.fold(0L) { acc, b -> (acc shl 7) or b.toLong() }
        val footer = if ((bytes[5].toInt() and 0x10) != 0) 10L else 0L
        return 10L + size + footer
    }

    /**
     * The catalogue's tracks from a search body, or an [IOException] when the
     * body is some other server's answer. Shape-checked, because a host that
     * answers every path with 200 would otherwise pass as this catalogue.
     */
    private fun catalogueTracks(body: String): List<MonoTrack> {
        val decoded = try {
            json.decodeFromString<SearchResponse>(body)
        } catch (e: IllegalArgumentException) {
            throw IOException("not a catalogue response", e)
        }
        return decoded.tracks?.map { row ->
            if (row.id.isNotBlank()) row else row.copy(id = row.resolvedId)
        } ?: throw IOException("not a catalogue response")
    }

    private fun defaultKindFor(base: String): Kind {
        hostKinds[base]?.let { return it }
        val host = base.toHttpUrlOrNull()?.host.orEmpty()
        return if (base == BASE || host.startsWith("conductor.")) Kind.CONDUCTOR else Kind.STREAMER
    }

    private fun searchPath(kind: Kind, encodedQuery: String, limit: Int): String = when (kind) {
        Kind.CONDUCTOR -> "/catalog/search/tracks?q=$encodedQuery&limit=$limit"
        Kind.STREAMER -> "/search/tracks?q=$encodedQuery&limit=$limit"
    }

    private suspend fun searchHost(base: String, encodedQuery: String, limit: Int): List<MonoTrack> {
        val memo = hostKinds[base]
        val host = base.toHttpUrlOrNull()?.host.orEmpty()
        val order = when {
            memo == Kind.CONDUCTOR || base == BASE || host.startsWith("conductor.") -> listOf(Kind.CONDUCTOR)
            memo == Kind.STREAMER || host.startsWith("tracks.") -> listOf(Kind.STREAMER)
            else -> listOf(Kind.CONDUCTOR, Kind.STREAMER)
        }
        for ((idx, kind) in order.withIndex()) {
            try {
                val body = get("$base${searchPath(kind, encodedQuery, limit)}", base)
                val tracks = catalogueTracks(body)
                hostKinds[base] = kind
                return tracks
            } catch (e: HttpStatusException) {
                if (e.code == 404 && idx < order.lastIndex) continue
                throw e
            }
        }
        throw IOException("not a catalogue response")
    }

    /**
     * Whether [host] answers a search in this catalogue's shape. Used by the
     * mirror editor's Test button, so a host that speaks another API, or none,
     * fails the test instead of being saved. Swallows, never throws.
     */
    suspend fun probeHost(host: String): Boolean = withContext(Dispatchers.IO) {
        val target = normalizeServers(listOf(host)).firstOrNull() ?: return@withContext false
        if (rateLimitRemainingS(target) > 0L) return@withContext true
        try {
            searchHost(target, "a", 1)
            true
        } catch (e: RateLimitException) {
            recordRateLimit(target, e.retryAfterS)
            true
        } catch (e: Exception) {
            ensureActive()
            TrackLog.d(TAG, "  ✗ probeHost on $target failed: ${e.message}")
            false
        }
    }

    /**
     * True when any candidate host answers a search in this catalogue's shape.
     * Swallows, never throws.
     *
     * Does not move [activeBase]. A health check proves a host answers, not
     * that it serves files, and letting it choose the host is how one page
     * that answers every path could stand in front of every later resolve.
     */
    suspend fun probe(): Boolean = withContext(Dispatchers.IO) {
        for (candidate in getCandidateBases()) {
            ensureActive()
            if (rateLimitRemainingS(candidate) > 0L) continue
            val ok = try {
                searchHost(candidate, "a", 1)
                clearDown(candidate)
                true
            } catch (e: RateLimitException) {
                recordRateLimit(candidate, e.retryAfterS)
                false
            } catch (e: Exception) {
                ensureActive()
                markDown(candidate, e.message)
                false
            }
            if (ok) return@withContext true
        }
        false
    }

    suspend fun searchTracks(query: String, limit: Int = 25): List<MonoTrack> = withContext(Dispatchers.IO) {
        val q = query.trim().takeIf { it.isNotEmpty() } ?: return@withContext emptyList()
        val deadline = deadlineAfter(SEARCH_BUDGET_MS)
        val encodedQuery = encode(q)
        val clampedLimit = limit.coerceIn(1, 50)
        for ((index, candidate) in getCandidateBases().withIndex()) {
            ensureActive()
            val waitLeftS = rateLimitRemainingS(candidate)
            if (waitLeftS > 0L) {
                TrackLog.d(TAG, "  ✗ hires direct $candidate busy; retry in ${waitLeftS}s")
                continue
            }
            if (index > 0 && System.nanoTime() >= deadline) {
                TrackLog.d(TAG, "  ✗ hires direct catalogue search out of time before $candidate")
                break
            }
            val result = try {
                val tracks = searchHost(candidate, encodedQuery, clampedLimit)
                    .filter { it.playable != false && it.resolvedId.isNotBlank() }
                clearDown(candidate)
                activeBase = candidate
                tracks
            } catch (e: RateLimitException) {
                recordRateLimit(candidate, e.retryAfterS)
                TrackLog.d(TAG, "  ✗ hires direct catalogue search rate-limited on $candidate (${e.retryAfterS}s)")
                null
            } catch (e: Exception) {
                ensureActive()
                TrackLog.d(TAG, "  ✗ hires direct catalogue search on $candidate failed: ${e.message}")
                markDown(candidate, e.message)
                null
            }
            if (result != null) return@withContext result
        }
        emptyList()
    }

    /**
     * Verifies the file answers, is a FLAC, and measures it, following 5xx
     * backoff. Null when the host lacks the file (4xx), stays down, answers
     * with something that is not a FLAC, or hands over a below-lossless file
     * in a FLAC container: all are misses to walk past.
     *
     * Only a verified file makes its host the active one.
     *
     * [alternates] are other releases of the same recording ([sameRecording]),
     * tried in order once [id] is refused everywhere: the catalogue serves
     * some releases as AAC in MP4 and others of the same recording as FLAC.
     * One [RESOLVE_BUDGET_MS] covers all of them, so the extra tries never
     * outlast the playback gate.
     */
    suspend fun resolveFile(
        id: String,
        durationMs: Long?,
        alternates: List<String> = emptyList(),
    ): ResolvedFile? = withContext(Dispatchers.IO) {
        val duration = normalizeDurationMs(durationMs)
        val deadline = deadlineAfter(RESOLVE_BUDGET_MS)
        val ids = (listOf(id) + alternates.take(MAX_ALTERNATES)).filter { it.isNotBlank() }.distinct()
        // A host that failed in this lookup is not asked again in it, even when
        // every host is down and the candidate list falls back to all of them.
        val failedHere = mutableSetOf<String>()
        var attempts = 0
        for (fileId in ids) {
            for (candidate in getCandidateBases()) {
                ensureActive()
                if (candidate in failedHere) continue
                val waitLeftS = rateLimitRemainingS(candidate)
                if (waitLeftS > 0L) {
                    failedHere += candidate
                    TrackLog.d(TAG, "  ✗ hires direct $candidate busy; retry in ${waitLeftS}s")
                    continue
                }
                if (isKnownMiss(candidate, fileId)) {
                    TrackLog.d(TAG, "  ✗ hires direct $fileId was refused on $candidate lately; skipping")
                    continue
                }
                if (attempts > 0 && System.nanoTime() >= deadline) {
                    TrackLog.d(TAG, "  ✗ hires direct resolve out of time before $candidate")
                    return@withContext null
                }
                attempts++
                val verdict = when (defaultKindFor(candidate)) {
                    Kind.CONDUCTOR -> resolveConductorOn(candidate, fileId, duration, deadline)
                    Kind.STREAMER -> resolveFileOn(candidate, "$candidate/track/${encode(fileId)}", duration, deadline)
                }
                when (verdict) {
                    is FileVerdict.Found -> {
                        clearDown(candidate)
                        activeBase = candidate
                        if (fileId != id) {
                            TrackLog.d(TAG, "  ✓ hires direct another release of the recording ($fileId) is a FLAC")
                        }
                        return@withContext verdict.file
                    }
                    FileVerdict.Refused -> {
                        clearDown(candidate)
                        markMiss(candidate, fileId)
                    }
                    is FileVerdict.RateLimited -> {
                        failedHere += candidate
                        recordRateLimit(candidate, verdict.retryAfterS)
                    }
                    is FileVerdict.Failed -> {
                        failedHere += candidate
                        markDown(candidate, verdict.reason)
                    }
                    // Not down: the check may pass with a tap a moment from now.
                    FileVerdict.NeedsCheck -> failedHere += candidate
                }
            }
        }
        null
    }

    /** What one host said about one file. */
    private sealed interface FileVerdict {
        data class Found(val file: ResolvedFile) : FileVerdict

        /** The host answered, and the answer is no: not there, not a FLAC, or under the floor. */
        data object Refused : FileVerdict

        /** Server asked to slow down (429 Retry-After). */
        data class RateLimited(val retryAfterS: Long) : FileVerdict

        /** No answer worth believing: unreachable, overloaded, or turning this client away. */
        data class Failed(val reason: String) : FileVerdict

        /** One of Monochrome's own hosts, which streams only after its quick check has passed. See [MonochromeSession]. */
        data object NeedsCheck : FileVerdict
    }

    private suspend fun resolveConductorOn(
        base: String,
        fileId: String,
        duration: Long?,
        deadline: Long,
    ): FileVerdict {
        val gated = MonochromeSession.gates(base)
        var held = if (gated) MonochromeSession.current() else null
        var renewed = false
        var failedRid: String? = null
        var sawRefused = false
        var attempt = 0
        while (attempt < MAX_PLAY_ATTEMPTS) {
            coroutineContext.ensureActive()
            val query = buildString {
                append("q=lossless")
                if (!failedRid.isNullOrEmpty()) append("&failed=").append(encode(failedRid))
            }
            val playUrl = "$base/v2/play/${encode(fileId)}?$query"
            val signedPlayUrl = if (gated) MonochromeSession.withSession(playUrl, held) else playUrl

            val playBody = try {
                fetchJson(signedPlayUrl)
            } catch (e: HttpStatusException) {
                when {
                    e.code == 401 && gated && !renewed -> {
                        renewed = true
                        MonochromeSession.forget()
                        held = MonochromeSession.fresh()
                        if (held == null) {
                            TrackLog.d(TAG, "  ✗ hires direct: ${MonochromeSession.NOT_PASSED}")
                            return FileVerdict.NeedsCheck
                        }
                        continue
                    }
                    e.code == 429 -> {
                        val waitS = parseRetryAfterSeconds(e.retryAfterHeader, e.body)
                        return FileVerdict.RateLimited(waitS)
                    }
                    e.code == 404 -> return FileVerdict.Refused
                    e.code >= 500 && attempt < RETRY_DELAYS_MS.size -> {
                        val wait = RETRY_DELAYS_MS[attempt]
                        if (System.nanoTime() + wait * 1_000_000 >= deadline) return FileVerdict.Failed("HTTP ${e.code}")
                        delay(wait)
                        attempt++
                        continue
                    }
                    else -> return FileVerdict.Failed("HTTP ${e.code}")
                }
            } catch (e: IOException) {
                TrackLog.d(TAG, "  ✗ hires direct /v2/play failed on $base: ${e.message}")
                return FileVerdict.Failed(e.message ?: "no answer")
            }

            val root = runCatching { json.parseToJsonElement(playBody) as? JsonObject }.getOrNull()
                ?: return FileVerdict.Failed("invalid play response")
            val rawAudioUrl = (root["url"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return FileVerdict.Failed("missing stream url")
            val audioUrl = resolveUrl(base, rawAudioUrl)
                ?: return FileVerdict.Failed("invalid stream url")
            val rid = (root["rid"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

            val startedAt = clock()
            val probe = try {
                probeStream(audioUrl)
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                val elapsedMs = (clock() - startedAt).coerceAtLeast(0L)
                if (rid != null) reportPlayAsync(base, rid, ok = false, ms = elapsedMs, lossless = false)
                TrackLog.d(TAG, "  ✗ hires direct CDN probe failed: ${e.message}")
                if (rid == null) break
                failedRid = rid
                attempt++
                continue
            }
            val elapsedMs = (clock() - startedAt).coerceAtLeast(0L)

            if (probe.code == 429) {
                if (rid != null) reportPlayAsync(base, rid, ok = false, ms = elapsedMs, lossless = false)
                return FileVerdict.RateLimited(probe.retryAfterS ?: DEFAULT_RETRY_AFTER_S)
            }

            if (probe.code == 200 || probe.code == 206) {
                val measured = measuredKbps(probe.lengthBytes, duration)
                val validFlac = probe.flacInfo != null && (measured == null || measured >= MIN_GENUINE_KBPS)
                if (validFlac) {
                    if (rid != null) reportPlayAsync(base, rid, ok = true, ms = elapsedMs, lossless = true)
                    return FileVerdict.Found(fileFrom(audioUrl, probe.lengthBytes, duration, probe.flacInfo))
                }
                TrackLog.w(TAG, "  ✗ hires direct $audioUrl failed FLAC verification; failing over")
                sawRefused = true
            }

            if (rid != null) reportPlayAsync(base, rid, ok = false, ms = elapsedMs, lossless = false)
            if (rid == null) break
            failedRid = rid
            attempt++
        }
        return if (sawRefused) FileVerdict.Refused else FileVerdict.Failed("conductor play failed")
    }

    private fun reportPlayAsync(base: String, rid: String, ok: Boolean, ms: Long, lossless: Boolean) {
        val url = "$base/v2/report/${encode(rid)}"
        val payload = buildJsonObject {
            put("ok", ok)
            put("ms", ms)
            put("lossless", lossless)
        }.toString()
        runReport {
            runCatching {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", MonochromeSession.userAgent)
                    .post(payload.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                    .build()
                client.newCall(request).execute().close()
            }
        }
    }

    private fun resolveUrl(base: String, target: String): String? = runCatching {
        val resolved = URI("${base.trimEnd('/')}/").resolve(target)
        val scheme = resolved.scheme?.lowercase()
        if (scheme == "http" || scheme == "https") resolved.toString() else null
    }.getOrNull()

    private suspend fun resolveFileOn(base: String, url: String, duration: Long?, deadline: Long): FileVerdict {
        // Monochrome's own hosts stream only with the session from its quick
        // check, carried in the URL, so the player's own requests carry it too.
        // [url] stays the one logged, without it.
        val gated = MonochromeSession.gates(url)
        var signed = if (gated) MonochromeSession.withSession(url, MonochromeSession.current()) else url
        var renewed = false
        repeat(RETRY_DELAYS_MS.size + 1) { attempt ->
            coroutineContext.ensureActive()
            val probe = try {
                probeStream(signed)
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                TrackLog.d(TAG, "  ✗ hires direct probe failed on $url: ${e.message}")
                return FileVerdict.Failed(e.message ?: "no answer")
            }
            if (probe.code == 401 && gated && !renewed) {
                // No session, or one Monochrome no longer takes: run the check, once.
                renewed = true
                MonochromeSession.forget()
                val fresh = MonochromeSession.fresh()
                if (fresh == null) {
                    TrackLog.d(TAG, "  ✗ hires direct: ${MonochromeSession.NOT_PASSED}")
                    return FileVerdict.NeedsCheck
                }
                signed = MonochromeSession.withSession(url, fresh)
                return@repeat
            }
            if (probe.code == 429) {
                return FileVerdict.RateLimited(probe.retryAfterS ?: DEFAULT_RETRY_AFTER_S)
            }
            if (probe.code == 200 || probe.code == 206) {
                if (probe.flacInfo == null) {
                    TrackLog.w(TAG, "  ✗ hires direct $url did not answer with a FLAC; refusing")
                    return FileVerdict.Refused
                }
                val measured = measuredKbps(probe.lengthBytes, duration)
                if (measured != null && measured < MIN_GENUINE_KBPS) {
                    TrackLog.w(TAG, "  ✗ hires direct file below lossless floor; refusing")
                    return FileVerdict.Refused
                }
                return FileVerdict.Found(fileFrom(signed, probe.lengthBytes, duration, probe.flacInfo))
            }
            // Not there is about the file; any other 4xx (403) is about
            // this client, and no other file on the host will fare better.
            if (probe.code == 404 || probe.code == 410) return FileVerdict.Refused
            if (probe.code < 500 || attempt >= RETRY_DELAYS_MS.size) return FileVerdict.Failed("HTTP ${probe.code}")
            val wait = RETRY_DELAYS_MS[attempt]
            if (System.nanoTime() + wait * 1_000_000 >= deadline) return FileVerdict.Failed("HTTP ${probe.code}")
            delay(wait)
        }
        return FileVerdict.Failed("no answer")
    }

    private fun deadlineAfter(budgetMs: Long): Long = System.nanoTime() + budgetMs * 1_000_000

    private data class StreamProbe(
        val code: Int,
        val lengthBytes: Long,
        val flacInfo: FlacInfo? = null,
        val retryAfterS: Long? = null,
    )

    private fun probeStream(url: String): StreamProbe {
        val first = readRange(url, from = 0)
        if (first.code == 429) return StreamProbe(first.code, 0L, retryAfterS = first.retryAfterS)
        if (first.code != 200 && first.code != 206) return StreamProbe(first.code, 0L)
        var header = first.bytes
        id3TagLength(header)?.let { offset ->
            val behindTag = readRange(url, from = offset)
            header = if (behindTag.code == 200 || behindTag.code == 206) behindTag.bytes else ByteArray(0)
        }
        val total = first.totalBytes ?: headLength(url)
        return StreamProbe(first.code, total, parseFlacStreamInfo(header))
    }

    private class RangeRead(
        val code: Int,
        val totalBytes: Long?,
        val bytes: ByteArray,
        val retryAfterS: Long? = null,
    )

    private fun readRange(url: String, from: Long): RangeRead {
        val request = Request.Builder().url(url)
            .header("User-Agent", MonochromeSession.userAgent)
            .header("Range", "bytes=$from-${from + HEADER_PROBE_BYTES - 1}")
            .build()
        client.newCall(request).execute().use { response ->
            val code = response.code
            if (code == 429) {
                val waitS = parseRetryAfterSeconds(
                    response.header("Retry-After"),
                    runCatching { response.body.string() }.getOrNull(),
                )
                return RangeRead(code, null, ByteArray(0), retryAfterS = waitS)
            }
            if (code != 200 && code != 206) return RangeRead(code, null, ByteArray(0))
            val total = if (code == 206) {
                response.header("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull()
            } else {
                // Range ignored: the whole file is coming, so its length is the file's.
                response.header("Content-Length")?.toLongOrNull()
            }?.takeIf { it > 0 }
            val source = response.body.source()
            if (code == 200 && from > 0) {
                // Range ignored on a read past a tag: reaching the offset means
                // downloading up to it, which is only worth it for a tag's worth.
                if (from > MAX_ID3_SKIP_BYTES) return RangeRead(code, total, ByteArray(0))
                source.skip(from)
            }
            source.request(HEADER_PROBE_BYTES.toLong())
            val available = minOf(HEADER_PROBE_BYTES.toLong(), source.buffer.size)
            return RangeRead(code, total, source.readByteArray(available))
        }
    }

    /** The file's size from a HEAD, for a server that withheld it from the ranged answer. 0 when unknown. */
    private fun headLength(url: String): Long = try {
        val request = Request.Builder().url(url).head()
            .header("User-Agent", MonochromeSession.userAgent)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) 0L
            else response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: 0L
        }
    } catch (e: IOException) {
        0L
    }

    /** Seconds and milliseconds arrive interchangeably; milliseconds win. */
    fun normalizeDurationMs(durationMs: Long?): Long? {
        val duration = durationMs?.takeIf { it > 0 } ?: return null
        return if (duration <= 10_000) duration * 1000 else duration
    }

    /** Average bitrate from measured size, or null when either side is unknown. */
    fun measuredKbps(sizeBytes: Long, durationMs: Long?): Int? {
        val duration = durationMs?.takeIf { it > 0 } ?: return null
        if (sizeBytes <= 0) return null
        return (((sizeBytes * 8L * 1000L) / duration) / 1000L).toInt()
    }

    fun fileFrom(url: String, sizeBytes: Long, durationMs: Long?): ResolvedFile =
        fileFrom(url, sizeBytes, durationMs, null)

    /**
     * File size over duration to average bitrate, then the exact resolution
     * from STREAMINFO or least resolution that bitrate implies.
     */
    fun fileFrom(url: String, sizeBytes: Long, durationMs: Long?, flacInfo: FlacInfo? = null): ResolvedFile {
        val kbps = measuredKbps(sizeBytes, durationMs) ?: (CD_PCM_BITRATE / 1000)
        val bitDepth = flacInfo?.bitDepth ?: if (kbps > CD_PCM_BITRATE / 1000) 24 else 16
        val sampleRateHz = flacInfo?.sampleRateHz ?: if (kbps > HIRES_PCM_BITRATE / 1000) 96_000 else 44_100
        return ResolvedFile(
            url = url,
            kbps = kbps,
            bitDepth = bitDepth,
            sampleRateHz = sampleRateHz,
        )
    }

    /** Whether two runtimes name the same recording within tolerance. */
    fun durationsMatch(expectedSec: Int?, actualMs: Long?, toleranceSec: Int = 5): Boolean {
        if (expectedSec == null || expectedSec <= 0) return true
        val actual = normalizeDurationMs(actualMs)?.div(1000)?.toInt() ?: return true
        return abs(expectedSec - actual) <= max(toleranceSec, expectedSec / 10)
    }

    // ── Matching ──────────────────────────────────────────────────────
    // ISRC-exact first; anything else must share an artist credit, because
    // the search returns covers next to originals.
    //
    // Title matching lives here rather than in the source so every caller
    // ranks rows the same way: strip featured/remaster/version noise and
    // refuse a result carrying a modifier the request lacks, so a live cut
    // never stands in for the studio recording.

    private val MODIFIERS = listOf(
        "karaoke", "remix", "live", "instrumental", "version", "edit",
        "acoustic", "reprise", "demo", "session", "cover", "tribute",
        "orchestral", "piano",
    )

    private val MODIFIER_REGEX = Regex(
        """\b(?:${MODIFIERS.joinToString("|")})\b""",
        RegexOption.IGNORE_CASE
    )

    fun normalizeTitle(title: String): String {
        var t = title.replace(Regex("[áàäâã]"), "a")
            .replace(Regex("[éèëê]"), "e")
            .replace(Regex("[íìïî]"), "i")
            .replace(Regex("[óòöôõ]"), "o")
            .replace(Regex("[úùüû]"), "u")
            .replace("ñ", "n").replace("Ñ", "N")
            .trim()
        t = t.substringBefore("(").trim()
        t = t.substringBefore("[").trim()
        t = t.substringBefore(" - ").trim()
        val lower = t.lowercase()
        t = t.substringBefore(" feat", t).trim().let {
            if (lower.contains(" feat")) it.substring(0, lower.indexOf(" feat")).trim() else it
        }
        val lower2 = t.lowercase()
        t = if (" ft." in lower2) t.substring(0, lower2.indexOf(" ft.")).trim() else t
        val lower3 = t.lowercase()
        t = if ("remaster" in lower3) t.substring(0, lower3.indexOf("remaster")).trim() else t
        return t
    }

    fun titlesMatch(search: String, result: String): Boolean {
        val s = normalizeTitle(search).lowercase()
        val r = normalizeTitle(result).lowercase()
        if (s.isEmpty() || r.isEmpty()) return false
        return r.contains(s) || s.contains(r)
    }

    fun hasModifier(title: String): Boolean {
        return MODIFIER_REGEX.containsMatchIn(title)
    }

    /** A result is playable for a request when titles match and it adds no new modifier. */
    fun isPlayableMatch(request: String, result: String): Boolean {
        if (!titlesMatch(request, result)) return false
        return !(hasModifier(result) && !hasModifier(request))
    }

    private const val KEEP = "abcdefghijklmnopqrstuvwxyz0123456789 "

    fun simplify(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val kept = StringBuilder()
        for (ch in value.lowercase()) {
            if (ch in KEEP) kept.append(ch)
        }
        return kept.toString().trim()
    }

    /** ISRC hits first, everything else in catalogue order. */
    fun rankByIsrc(items: List<MonoTrack>, isrc: String?): List<MonoTrack> {
        if (items.isEmpty()) return items
        val wanted = isrc?.takeIf { it.isNotBlank() }?.uppercase() ?: return items
        return items.filter { it.isrc?.uppercase() == wanted } +
            items.filter { it.isrc?.uppercase() != wanted }
    }

    /**
     * Drops results that only share the title: an ISRC hit always survives,
     * anything else has to be credited to one of the track's artists.
     */
    fun plausible(items: List<MonoTrack>, artists: List<String>, isrc: String?): List<MonoTrack> {
        if (items.isEmpty()) return items
        val wanted = artists.map { simplify(it) }.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return items
        val exact = isrc?.takeIf { it.isNotBlank() }?.uppercase().orEmpty()
        return items.filter { item ->
            if (exact.isNotEmpty() && item.isrc?.uppercase() == exact) return@filter true
            item.resolvedArtists.any { credit ->
                val simplified = simplify(credit)
                simplified.isNotEmpty() && wanted.any { simplified.contains(it) || it.contains(simplified) }
            }
        }
    }

    /** Most other releases of one recording a lookup tries after the row it was given. */
    const val MAX_ALTERNATES = 2

    /** Two rows this close in length, with one ISRC, are one recording. */
    private const val SAME_RECORDING_MS = 3_000L

    /**
     * Ids of other rows in [rows] holding the same recording as [row]: the
     * same ISRC, and the same length within [SAME_RECORDING_MS] when both
     * rows state one. The catalogue lists a recording once per release it is
     * on, and one release's file can be AAC where another's is a FLAC, so a
     * refused row has somewhere to go before this catalogue gives up on it.
     * Empty for a row with no ISRC: a title alone does not name a recording.
     */
    fun sameRecording(row: MonoTrack, rows: List<MonoTrack>): List<String> {
        val isrc = row.isrc?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val length = normalizeDurationMs(row.durationMs)
        return rows.asSequence()
            .filter { it.id.isNotBlank() && it.id != row.id && it.playable != false }
            .filter { it.isrc?.trim()?.uppercase() == isrc }
            .filter { other ->
                val otherLength = normalizeDurationMs(other.durationMs)
                length == null || otherLength == null || abs(length - otherLength) <= SAME_RECORDING_MS
            }
            .map { it.id }
            .distinct()
            .take(MAX_ALTERNATES)
            .toList()
    }

    // ── A server from a site's link ───────────────────────────────────
    // People pass around a Monochrome site's address, not its server's, and
    // a site names its server in its own scripts (monochrome.st's bundle
    // names tracks.monochrome.st). So a pasted link that is not a server
    // itself is read for one.

    private const val MAX_SCRIPTS = 8
    private const val MAX_SERVER_CANDIDATES = 8
    private const val MAX_PAGE_BYTES = 512L * 1024
    private const val MAX_SCRIPT_BYTES = 4L * 1024 * 1024
    private val SCRIPT_SRC = Regex("""<script[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val MODULE_PRELOAD_HREF = Regex(
        """<link[^>]+rel\s*=\s*["']modulepreload["'][^>]+href\s*=\s*["']([^"']+)["']|<link[^>]+href\s*=\s*["']([^"']+)["'][^>]+rel\s*=\s*["']modulepreload["']""",
        RegexOption.IGNORE_CASE,
    )
    private val SERVER_LINK = Regex("""https://[a-z0-9-]+(?:\.[a-z0-9-]+)+""", RegexOption.IGNORE_CASE)

    /**
     * The catalogue server behind [link], or null when none answers: the link
     * itself or its site's root when either answers a search in this
     * catalogue's shape, else the first `conductor.` or `tracks.` server named in
     * the page or its own scripts that does. Network, bounded: one page, [MAX_SCRIPTS]
     * same-site scripts, [MAX_SERVER_CANDIDATES] probes.
     */
    suspend fun discoverServer(link: String): String? = discoverServer(link) { probeHost(it) }

    internal suspend fun discoverServer(
        link: String,
        answers: suspend (String) -> Boolean,
    ): String? = withContext(Dispatchers.IO) {
        val base = normalizeServers(listOf(link)).firstOrNull() ?: return@withContext null
        val site = base.toHttpUrlOrNull()?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)?.build()
            ?: return@withContext null
        val siteRoot = site.toString().trimEnd('/')
        val tried = mutableSetOf<String>()
        for (direct in listOf(base, siteRoot)) {
            if (tried.add(direct) && answers(direct)) return@withContext direct
        }
        val page = fetchText(site.toString(), "text/html,*/*", MAX_PAGE_BYTES) ?: return@withContext null
        var probes = 0
        for (candidate in serverLinksIn(page)) {
            if (!tried.add(candidate)) continue
            if (probes++ >= MAX_SERVER_CANDIDATES) return@withContext null
            if (answers(candidate)) return@withContext candidate
        }
        for (script in scriptSources(page, site)) {
            ensureActive()
            val body = fetchText(script, "*/*", MAX_SCRIPT_BYTES) ?: continue
            for (candidate in serverLinksIn(body)) {
                if (!tried.add(candidate)) continue
                if (probes++ >= MAX_SERVER_CANDIDATES) return@withContext null
                if (answers(candidate)) return@withContext candidate
            }
        }
        null
    }

    /**
     * Saved lines as servers: a site link becomes the server its scripts
     * name, and a line nothing answers for stays as typed, so saving while
     * offline loses nothing — that host is only passed over until it answers.
     */
    suspend fun resolveServerLinks(raw: List<String>): List<String> =
        normalizeServers(normalizeServers(raw).map { discoverServer(it) ?: it })

    /** The page's own scripts and modulepreloads, resolved against [site]: other sites' scripts are not read. */
    internal fun scriptSources(html: String, site: HttpUrl): List<String> =
        (SCRIPT_SRC.findAll(html).map { it.groupValues[1] } +
            MODULE_PRELOAD_HREF.findAll(html).map { it.groupValues[1].ifEmpty { it.groupValues[2] } })
            .mapNotNull { site.resolve(it.trim()) }
            .filter { it.scheme == site.scheme && it.host == site.host && it.port == site.port }
            .map { it.toString() }
            .distinct()
            .take(MAX_SCRIPTS)
            .toList()

    /** `conductor.` and `tracks.` servers named in a page or script, minus known-incompatible hosts. */
    internal fun serverLinksIn(script: String): List<String> = normalizeServers(
        SERVER_LINK.findAll(script)
            .map { it.value.lowercase() }
            .filter {
                val host = it.toHttpUrlOrNull()?.host ?: return@filter false
                host.startsWith("conductor.") || host.startsWith("tracks.")
            }
            .sortedBy { if (it.toHttpUrlOrNull()?.host?.startsWith("conductor.") == true) 0 else 1 }
            .toList(),
    )

    /** At most [maxBytes] of a text body, or null on any failure. */
    private fun fetchText(url: String, accept: String, maxBytes: Long): String? {
        val request = try {
            Request.Builder().url(url)
                .header("Accept", accept)
                .header("User-Agent", MonochromeSession.userAgent)
                .build()
        } catch (e: IllegalArgumentException) {
            return null
        }
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val source = response.body.source()
                source.request(maxBytes)
                source.buffer.readUtf8(minOf(maxBytes, source.buffer.size))
            }
        } catch (e: IOException) {
            null
        }
    }

    /**
     * A JSON read. On one of Monochrome's own hosts it carries the session from
     * its quick check when one is held, and a refusal for want of one runs the
     * check and asks once more. See [MonochromeSession].
     */
    private suspend fun get(url: String, rateLimitBase: String? = null): String {
        val run: (String) -> String = { target ->
            try {
                fetchJson(target)
            } catch (e: HttpStatusException) {
                if (e.code == 429 && rateLimitBase != null) {
                    throw RateLimitException(parseRetryAfterSeconds(e.retryAfterHeader, e.body))
                }
                throw e
            }
        }
        if (!MonochromeSession.gates(url)) return run(url)
        try {
            return run(MonochromeSession.withSession(url, MonochromeSession.current()))
        } catch (e: HttpStatusException) {
            if (e.code != 401) throw e
        }
        MonochromeSession.forget()
        val fresh = MonochromeSession.fresh() ?: throw IOException(MonochromeSession.NOT_PASSED)
        return run(MonochromeSession.withSession(url, fresh))
    }

    private class HttpStatusException(
        val code: Int,
        val retryAfterHeader: String? = null,
        val body: String? = null,
    ) : IOException("HTTP $code")

    private class RateLimitException(val retryAfterS: Long) : IOException("HTTP 429")

    private fun fetchJson(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("User-Agent", MonochromeSession.userAgent)
            .build()
        return client.newCall(request).execute().use { response ->
            val rawBody = response.body.string()
            if (!response.isSuccessful) {
                throw HttpStatusException(response.code, response.header("Retry-After"), rawBody)
            }
            rawBody.takeIf { it.isNotBlank() } ?: throw IOException("Empty response")
        }
    }

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}

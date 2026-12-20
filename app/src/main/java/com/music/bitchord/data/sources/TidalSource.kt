package com.music.bitchord.data.sources

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.tidal.TidalApi
import com.music.bitchord.data.tidal.TidalInstances
import java.util.Locale

private const val TAG = "BitChord"

/**
 * Tidal Hi-Fi through compatible instances: genuine lossless FLAC streamed
 * straight from the CDN side.
 *
 * Adapted from Auris (https://github.com/OreoMuncher45/Auris, GNU GPL v3).
 *
 * Two protocols, live standard first: the tracks protocol
 * (`/search/tracks` + direct `/track/{id}` bytes) and hifi-api v2
 * (`/search/?s=` + base64 manifests). Track ids pack their protocol, and the
 * minting endpoint is memoized, so stream() never guesses.
 */
class TidalSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.TIDAL

    companion object {
        /**
         * Floor for a genuine lossless file: anything under this wearing a
         * `.flac` name is a transcode and is refused.
         */
        const val MIN_GENUINE_KBPS = 300L
    }

    override val displayName: String get() = config.label.ifBlank {
        config.baseUrl.substringAfter("://").substringBefore('/').ifBlank { SourceKind.TIDAL.label }
    }

    override suspend fun health(): SourceHealth {
        val base = TidalApi.normalize(config.baseUrl)
            ?: return SourceHealth.Rejected("That is not a usable instance address")
        return try {
            val live = TidalInstances.firstLiveEndpoint(base)
            when {
                live == null -> SourceHealth.Rejected("Lossless source unreachable")
                live == base -> SourceHealth.Ok(null)
                else -> {
                    val host = live.substringAfter("://").substringBefore('/')
                    SourceHealth.Ok("Failover: $host")
                }
            }
        } catch (e: Exception) {
            SourceHealth.Unreachable(e.message ?: "No answer")
        }
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
    ): List<Song> {
        for (endpoint in TidalInstances.endpoints(config.baseUrl)) {
            val memo = TidalApi.knownProtocol(endpoint)
            if (memo != TidalApi.Protocol.HIFI) {
                val tracks = try {
                    TidalApi.searchTracks(endpoint, query, limit)
                } catch (e: Exception) {
                    TrackLog.d(TAG, "  ✗ tidal tracks search failed: ${e.message}")
                    null
                }
                if (tracks != null) {
                    TidalApi.noteProtocol(endpoint, TidalApi.Protocol.TRACKS)
                    if (tracks.isEmpty()) continue
                    TrackLog.d(TAG, "  ✓ tidal ${tracks.size} rows (tracks)")
                    return tracks.take(limit).map { it.toSong(endpoint) }
                }
            }
            if (memo != TidalApi.Protocol.TRACKS) {
                val hifi = try {
                    TidalApi.search(endpoint, query, limit)
                } catch (e: Exception) {
                    TrackLog.d(TAG, "  ✗ tidal hifi search failed: ${e.message}")
                    TidalApi.forgetProtocol(endpoint)
                    continue
                }
                if (hifi.isEmpty()) continue
                TidalApi.noteProtocol(endpoint, TidalApi.Protocol.HIFI)
                TrackLog.d(TAG, "  ✓ tidal ${hifi.size} rows (hifi)")
                return hifi.take(limit).map { it.toSong(endpoint) }
            }
        }
        return emptyList()
    }

    private fun TidalApi.TidalTrack.toSong(endpoint: String): Song {
        val packed = TidalApi.packId(protocol, id)
        TidalApi.memoizeOrigin(packed, endpoint, durationSec)
        val duration = durationSec?.let { s -> "%d:%02d".format(Locale.ROOT, s / 60, s % 60) }
        return Song(
            videoId = SourceRegistry.trackKey(config.id, packed),
            title = title,
            artist = artist,
            albumName = album,
            thumbnailUrl = artDirectUrl ?: coverSlug?.let { TidalApi.coverUrl(it) },
            durationText = duration,
            sourceQuality = when (audioQuality) {
                TidalApi.HI_RES, TidalApi.LOSSLESS -> "LOSSLESS"
                TidalApi.HIGH -> "HIGH"
                else -> null
            },
            sourceHiRes = audioQuality == TidalApi.HI_RES,
            isExplicit = explicit,
        )
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val (protocol, id) = TidalApi.unpackId(trackId)
        if (protocol == TidalApi.Protocol.TRACKS) {
            val origin = TidalApi.originOf(trackId)
            val base = origin?.base
                ?: TidalInstances.endpoints(config.baseUrl).firstOrNull()
                ?: return null
            val url = TidalApi.tracksStreamUrl(base, id)
            val durationSec = origin?.durationSec
            val probe = TidalApi.probeTracksFile(url)
            if (probe.confirmedNotFlac) {
                TrackLog.w(TAG, "  ✗ tidal $id is not a FLAC stream; refusing")
                return null
            }
            val sizeBytes = probe.totalBytes
            if (durationSec != null && durationSec > 60 && sizeBytes != null &&
                sizeBytes * 8L / durationSec / 1000L < MIN_GENUINE_KBPS
            ) {
                TrackLog.w(
                    TAG,
                    "  ✗ tidal $id is ${sizeBytes / 1024}KB for ${durationSec}s; refusing fake",
                )
                return null
            }
            val measuredKbps = if (durationSec != null && durationSec > 0 && sizeBytes != null) {
                ((sizeBytes * 8L / durationSec) / 1000L).toInt().takeIf { it > 0 }
            } else {
                null
            }
            TrackLog.d(TAG, "  ✓ tidal direct ${url.take(96)}")
            return SourceStream(
                url = url,
                format = StreamFormat(
                    codec = "flac",
                    kbps = measuredKbps,
                    sampleRateHz = probe.flacInfo?.sampleRateHz,
                    bitDepth = probe.flacInfo?.bitDepth,
                ),
                durationSec = durationSec,
            )
        }
        val tiers = when (request) {
            is StreamRequest.Lossless -> TidalApi.LOSSLESS_TIERS
            is StreamRequest.Capped -> if (request.maxKbps >= 1000) {
                listOf(TidalApi.LOSSLESS, TidalApi.HIGH)
            } else {
                listOf(TidalApi.HIGH, TidalApi.LOW)
            }
            is StreamRequest.Best -> listOf(TidalApi.HIGH)
        }
        for (endpoint in TidalInstances.endpoints(config.baseUrl)) {
            val answer = try {
                TidalApi.streamUrl(endpoint, id, tiers)
            } catch (e: Exception) {
                TrackLog.d(TAG, "  ✗ tidal stream failed: ${e.message}")
                continue
            } ?: continue
            val codec = answer.mimeType?.substringAfter('/')?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotBlank() } ?: "flac"
            TrackLog.d(TAG, "  ✓ tidal ${answer.quality.ifBlank { "FLAC" }} ${answer.url.take(96)}")
            return SourceStream(
                url = answer.url,
                format = StreamFormat(codec = codec),
                belowRequest = request is StreamRequest.Lossless &&
                    answer.quality.isNotBlank() &&
                    answer.quality !in TidalApi.LOSSLESS_TIERS,
            )
        }
        return null
    }
}

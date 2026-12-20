package com.music.bitchord

import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TidalSource
import com.music.bitchord.data.tidal.TidalApi
import com.music.bitchord.data.tidal.TidalInstances
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies the Auris-ported Tidal Hi-Fi / FLAC dual-protocol pipeline:
 * tracks-protocol search & direct FLAC probing, hifi-api v2 search & base64
 * manifest decoding, failover across instances, and source priority ordering.
 */
class TidalSourceTest {

    private lateinit var primary: MockWebServer
    private lateinit var secondary: MockWebServer
    private val primaryRoutes = mutableMapOf<String, MockResponse>()
    private val secondaryRoutes = mutableMapOf<String, MockResponse>()

    @Before
    fun setUp() {
        primary = MockWebServer().apply {
            dispatcher = dispatcherFor(primaryRoutes)
            start()
        }
        secondary = MockWebServer().apply {
            dispatcher = dispatcherFor(secondaryRoutes)
            start()
        }
        TidalApi.resetForTests()
        TidalInstances.resetForTests()
    }

    @After
    fun tearDown() {
        TidalApi.resetForTests()
        TidalInstances.resetForTests()
        primary.shutdown()
        secondary.shutdown()
    }

    private fun dispatcherFor(routes: Map<String, MockResponse>) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
            val pathWithQuery = buildString {
                append(url.encodedPath)
                url.encodedQuery?.let { append("?").append(it) }
            }
            return routes[pathWithQuery]
                ?: routes[url.encodedPath]
                ?: MockResponse().setResponseCode(404)
        }
    }

    private fun baseUrl(server: MockWebServer) = server.url("/").toString().trimEnd('/')

    private fun flacHead(sampleRate: Int, bits: Int, channels: Int = 2): ByteArray {
        val bytes = ByteArray(42)
        "fLaC".forEachIndexed { i, c -> bytes[i] = c.code.toByte() }
        bytes[7] = 34
        bytes[18] = (sampleRate shr 12).toByte()
        bytes[19] = ((sampleRate shr 4) and 0xFF).toByte()
        bytes[20] = (((sampleRate and 0x0F) shl 4) or ((channels - 1) shl 1) or ((bits - 1) shr 4)).toByte()
        bytes[21] = (((bits - 1) and 0x0F) shl 4).toByte()
        return bytes
    }

    private fun partialFlac(sampleRate: Int, bits: Int, totalBytes: Long): MockResponse {
        val head = flacHead(sampleRate, bits)
        return MockResponse().setResponseCode(206)
            .setHeader("Content-Range", "bytes 0-${head.size - 1}/$totalBytes")
            .setBody(Buffer().write(head))
    }

    private fun innerId(videoId: String): String =
        SourceRegistry.parseTrackKey(videoId)?.second ?: error("not a track key: $videoId")

    @Test
    fun `tracks protocol searches and verifies direct FLAC bytes`() = runBlocking {
        val url = baseUrl(primary)
        TidalInstances.endpointsOverride = listOf(TidalInstances.Entry(url, "Primary"))
        primaryRoutes["/search/tracks"] = MockResponse().setResponseCode(200).setBody(
            """{"tracks":[
                {"id":"101","title":"Midnight City","artistNames":["M83"],"duration":243000,
                 "artwork":"https://art/m83.jpg","albumTitle":"Hurry Up, We're Dreaming","playable":true}
            ]}""",
        )
        primaryRoutes["/track/101"] = partialFlac(sampleRate = 96_000, bits = 24, totalBytes = 82_000_000L)

        val src = TidalSource(SourceConfig(kind = SourceKind.TIDAL, baseUrl = url))
        val rows = src.search("Midnight City", limit = 5)
        assertEquals(1, rows.size)
        assertEquals("LOSSLESS", rows[0].sourceQuality)

        val stream = src.stream(innerId(rows[0].videoId), StreamRequest.Lossless)
        assertNotNull(stream)
        assertEquals("flac", stream!!.format.codec)
        assertEquals(true, stream.format.isLossless)
        assertEquals(24, stream.format.bitDepth)
        assertEquals(96_000, stream.format.sampleRateHz)
        assertFalse(stream.belowRequest)
    }

    @Test
    fun `tracks protocol refuses non-FLAC HTML response and below-lossless files`() = runBlocking {
        val url = baseUrl(primary)
        TidalInstances.endpointsOverride = listOf(TidalInstances.Entry(url, "Primary"))
        primaryRoutes["/search/tracks"] = MockResponse().setResponseCode(200).setBody(
            """{"tracks":[
                {"id":"201","title":"Html Page","artistNames":["Artist"],"duration":200000},
                {"id":"202","title":"Fake Flac","artistNames":["Artist"],"duration":200000}
            ]}""",
        )
        primaryRoutes["/track/201"] = MockResponse().setResponseCode(200)
            .setBody("<html><body>Not a FLAC file</body></html>")
        primaryRoutes["/track/202"] = partialFlac(sampleRate = 44_100, bits = 16, totalBytes = 1_000_000L)

        val src = TidalSource(SourceConfig(kind = SourceKind.TIDAL, baseUrl = url))
        val rows = src.search("Artist", limit = 5)
        assertEquals(2, rows.size)
        assertNull(src.stream(innerId(rows[0].videoId), StreamRequest.Lossless))
        assertNull(src.stream(innerId(rows[1].videoId), StreamRequest.Lossless))
    }

    @Test
    fun `hifi-api v2 protocol searches and decodes base64 FLAC manifest`() = runBlocking {
        val url = baseUrl(primary)
        TidalInstances.endpointsOverride = listOf(TidalInstances.Entry(url, "HiFi"))
        primaryRoutes["/"] = MockResponse().setResponseCode(200).setBody("""{"version":"2.4"}""")
        primaryRoutes["/search/"] = MockResponse().setResponseCode(200).setBody(
            """{"data":{"items":[
                {"id":555,"title":"Resonance","artist":{"name":"HOME"},
                 "album":{"title":"Odyssey","cover":"1111-2222"},"duration":212,"audioQuality":"HI_RES_LOSSLESS"}
            ]}}""",
        )
        val manifest = Base64.getEncoder().encodeToString(
            """{"mimeType":"audio/flac","codecs":"flac","encryptionType":"NONE","urls":["https://cdn.example/555.flac"]}"""
                .toByteArray(Charsets.UTF_8),
        )
        primaryRoutes["/track/?id=555&quality=HI_RES_LOSSLESS"] = MockResponse().setResponseCode(200)
            .setBody("""{"data":{"audioQuality":"HI_RES_LOSSLESS","manifest":"$manifest"}}""")

        val src = TidalSource(SourceConfig(kind = SourceKind.TIDAL, baseUrl = url))
        assertTrue(src.health() is SourceHealth.Ok)

        val rows = src.search("Resonance", limit = 5)
        assertEquals(1, rows.size)
        assertEquals("LOSSLESS", rows[0].sourceQuality)
        assertTrue(rows[0].sourceHiRes)
        assertEquals("https://resources.tidal.com/images/1111/2222/640x640.jpg", rows[0].thumbnailUrl)

        val stream = src.stream(innerId(rows[0].videoId), StreamRequest.Lossless)
        assertNotNull(stream)
        assertEquals("https://cdn.example/555.flac", stream!!.url)
        assertEquals("flac", stream.format.codec)
        assertFalse(stream.belowRequest)
    }

    @Test
    fun `pickStream rejects encrypted manifests`() {
        val encrypted = Base64.getEncoder().encodeToString(
            """{"mimeType":"audio/flac","encryptionType":"WIDEVINE","urls":["https://cdn.example/x.flac"]}"""
                .toByteArray(Charsets.UTF_8),
        )
        assertNull(TidalApi.pickStream("""{"data":{"audioQuality":"LOSSLESS","manifest":"$encrypted"}}"""))
    }

    @Test
    fun `failover skips dead primary and streams from live secondary instance`() = runBlocking {
        val deadUrl = baseUrl(primary)
        val liveUrl = baseUrl(secondary)
        primary.shutdown()
        TidalInstances.endpointsOverride = listOf(
            TidalInstances.Entry(deadUrl, "Dead"),
            TidalInstances.Entry(liveUrl, "Live"),
        )
        secondaryRoutes["/"] = MockResponse().setResponseCode(200).setBody("""{"version":"2.1"}""")
        secondaryRoutes["/search/"] = MockResponse().setResponseCode(200).setBody(
            """{"data":{"items":[{"id":77,"title":"Teardrop","artists":[{"name":"Massive Attack"}],"duration":329,"audioQuality":"LOSSLESS"}]}}""",
        )
        val manifest = Base64.getEncoder().encodeToString(
            """{"mimeType":"audio/flac","encryptionType":"NONE","urls":["https://cdn.example/77.flac"]}"""
                .toByteArray(Charsets.UTF_8),
        )
        secondaryRoutes["/track/?id=77&quality=HI_RES_LOSSLESS"] = MockResponse().setResponseCode(404)
        secondaryRoutes["/track/?id=77&quality=LOSSLESS"] = MockResponse().setResponseCode(200)
            .setBody("""{"data":{"audioQuality":"LOSSLESS","manifest":"$manifest"}}""")

        val src = TidalSource(SourceConfig(kind = SourceKind.TIDAL, baseUrl = deadUrl))
        assertTrue(src.health() is SourceHealth.Ok)
        val rows = src.search("Teardrop", limit = 5)
        assertEquals(1, rows.size)

        val stream = src.stream(innerId(rows[0].videoId), StreamRequest.Lossless)
        assertNotNull(stream)
        assertEquals("https://cdn.example/77.flac", stream!!.url)
        assertFalse(stream.belowRequest)
    }

    @Test
    fun `identify detects custom hifi-api instance`() = runBlocking {
        val url = baseUrl(primary)
        primaryRoutes["/"] = MockResponse().setResponseCode(200).setBody("""{"version":"2.3"}""")
        val identified = SourceRegistry.identify(url).getOrThrow()
        assertEquals(SourceKind.TIDAL, identified.kind)
        assertEquals(url, identified.baseUrl)
    }

    @Test
    fun `lossless sources outrank JioSaavn and YouTube`() {
        assertTrue(SourceKind.TIDAL.rank < SourceKind.JIOSAAVN.rank)
        assertTrue(SourceKind.HIRES.rank < SourceKind.JIOSAAVN.rank)
        assertTrue(SourceKind.JIOSAAVN.rank < SourceKind.YOUTUBE.rank)

        val seeded = SourceRegistry.sourcesForInit(emptyList(), forceJioSaavnOff = true)
        val tidal = seeded.single { it.kind == SourceKind.TIDAL }
        assertTrue(tidal.enabled)
        assertEquals(TidalInstances.BUNDLED.first().url, tidal.baseUrl)
    }
}

package com.music.bitchord

import com.music.bitchord.data.sources.HiResMonochromeBackend
import com.music.bitchord.data.sources.HiresDirectSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.StreamRequest
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The Hi-Res source end to end against a real HTTP server: direct-catalogue
 * search mapping, HEAD-measured stream figures, fake-file refusal, and
 * every failure shaped as a miss rather than a fault.
 *
 * Deliberately narrow: this source is one backend with no accounts, tokens
 * or converters, and the tests cover exactly that surface.
 */
class HiresDirectSourceTest {

    private lateinit var server: MockWebServer
    private val routes = mutableMapOf<String, MockResponse>()
    private val seen = mutableListOf<RecordedRequest>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(seen) { seen += request }
                val path = request.requestUrl?.encodedPath.orEmpty()
                // Most specific first: a route for this exact Range, then for
                // this method, then for the path alone.
                val range = request.getHeader("Range")
                return range?.let { routes["$path|$it"] }
                    ?: routes["${request.method} $path"]
                    ?: routes[path]
                    ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
        HiResMonochromeBackend.baseOverride = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        HiResMonochromeBackend.resetForTests()
        server.shutdown()
    }

    private fun route(path: String, json: String, code: Int = 200) {
        routes[path] = MockResponse().setResponseCode(code).setBody(json)
    }

    private fun source() = HiresDirectSource(
        SourceConfig(kind = SourceKind.HIRES),
    )

    private fun catalogueJson() = """
        {"tracks":[
            {"id":"777","title":"Creepin","artistNames":["Metro Boomin"],"duration":221520,
             "artwork":"https://art/direct.jpg","albumTitle":"Heroes & Villains",
             "isrc":"USSM12208949","explicit":false,"playable":true},
            {"id":"778","title":"Creepin Karaoke","artistNames":["Metro Boomin"],"duration":221000,
             "playable":true}
        ]}
    """.trimIndent()

    private fun innerId(videoId: String): String =
        SourceRegistry.parseTrackKey(videoId)?.second ?: error("not a track key: $videoId")

    /** The first 42 bytes of a FLAC: marker, STREAMINFO block header, STREAMINFO. */
    private fun flacHead(sampleRate: Int, bits: Int, channels: Int = 2): ByteArray {
        val bytes = ByteArray(42)
        "fLaC".forEachIndexed { i, c -> bytes[i] = c.code.toByte() }
        bytes[7] = 34 // STREAMINFO length; type 0 in byte 4
        bytes[18] = (sampleRate shr 12).toByte()
        bytes[19] = ((sampleRate shr 4) and 0xFF).toByte()
        bytes[20] = (((sampleRate and 0x0F) shl 4) or ((channels - 1) shl 1) or ((bits - 1) shr 4)).toByte()
        bytes[21] = (((bits - 1) and 0x0F) shl 4).toByte()
        return bytes
    }

    /** A ranged answer the way the live host gives one: 206 with the file's total. */
    private fun partial(body: ByteArray, from: Long, total: String): MockResponse =
        MockResponse().setResponseCode(206)
            .setHeader("Content-Range", "bytes $from-${from + body.size - 1}/$total")
            .setBody(Buffer().write(body))

    @Test
    fun `search maps direct rows to tagged songs`() = runBlocking {
        route("/search/tracks", catalogueJson())
        val src = source()
        val rows = src.search("Creepin", limit = 10)
        assertEquals(1, rows.size)
        assertEquals("Creepin", rows[0].title)
        assertEquals("Metro Boomin", rows[0].artist)
        assertEquals("LOSSLESS", rows[0].sourceQuality)
        assertEquals("Heroes & Villains", rows[0].albumName)
        assertTrue(rows.all { it.videoId.startsWith("src:${src.configId}::") })
    }

    @Test
    fun `title matching ignores featured and remaster noise`() {
        assertTrue(HiResMonochromeBackend.titlesMatch("Blinding Lights", "Blinding Lights (Remastered)"))
        assertTrue(HiResMonochromeBackend.titlesMatch("Song feat. Someone", "Song"))
        assertTrue(!HiResMonochromeBackend.titlesMatch("Blinding Lights", "Save Your Tears"))
    }

    @Test
    fun `stream measures size into hi-res figures`() = runBlocking {
        route("/search/tracks", catalogueJson())
        routes["/track/777"] = partial(flacHead(96_000, 24), from = 0, total = "74310837")
        val src = source()
        val trackId = innerId(src.search("Creepin", limit = 5).single().videoId)
        val stream = src.stream(trackId, StreamRequest.Lossless)
        assertNotNull(stream)
        assertTrue(stream!!.url.contains("/track/777"))
        assertEquals("flac", stream.format.codec)
        assertEquals(true, stream.format.isLossless)
        assertEquals(2683, stream.format.kbps)
        assertEquals(24, stream.format.bitDepth)
        assertEquals(96_000, stream.format.sampleRateHz)
        assertEquals(false, stream.belowRequest)
        assertEquals(221, stream.durationSec)
    }

    @Test
    fun `stream refuses a below-lossless file`() = runBlocking {
        route(
            "/search/tracks",
            """{"tracks":[{"id":"888","title":"Creepin","artistNames":["Metro Boomin"],"duration":200000,"playable":true}]}""",
        )
        routes["/track/888"] = partial(flacHead(44_100, 16), from = 0, total = "1000000")
        val src = source()
        val trackId = innerId(src.search("Creepin", limit = 5).single().videoId)
        assertNull(src.stream(trackId, StreamRequest.Lossless))
    }

    @Test
    fun `stream refuses a page that is not a FLAC`() = runBlocking {
        // No duration on the origin, as after a restart: the size check has
        // nothing to compare against, so only the header can refuse this.
        routes["/track/779"] = MockResponse().setResponseCode(200)
            .setBody("<!doctype html><html><head><title>Monochrome</title></head><body></body></html>")
        assertNull(source().stream("m:779", StreamRequest.Lossless))
    }

    @Test
    fun `stream asks HEAD for the size when the range total is withheld`() = runBlocking {
        HiResMonochromeBackend.memoizeOrigin("m:780", HiResMonochromeBackend.Origin("780", 221_520))
        routes["/track/780|bytes=0-41"] = partial(flacHead(44_100, 16), from = 0, total = "*")
        routes["HEAD /track/780"] = MockResponse().setResponseCode(200)
            .setHeader("Content-Length", "30000000")
        val stream = source().stream("m:780", StreamRequest.Lossless)
        assertNotNull(stream)
        // 30 MB over 221.52s, not 42 bytes over it.
        assertEquals(1083, stream!!.format.kbps)
        assertEquals(16, stream.format.bitDepth)
        assertEquals(44_100, stream.format.sampleRateHz)
    }

    @Test
    fun `stream reads STREAMINFO behind an ID3 tag`() = runBlocking {
        HiResMonochromeBackend.memoizeOrigin("m:781", HiResMonochromeBackend.Origin("781", 221_520))
        val tag = ByteArray(42)
        "ID3".forEachIndexed { i, c -> tag[i] = c.code.toByte() }
        tag[3] = 4
        tag[8] = 0x02 // syncsafe 256: the audio starts at 10 + 256
        routes["/track/781|bytes=0-41"] = partial(tag, from = 0, total = "74310837")
        routes["/track/781|bytes=266-307"] = partial(flacHead(96_000, 24), from = 266, total = "74310837")
        val stream = source().stream("m:781", StreamRequest.Lossless)
        assertNotNull(stream)
        assertEquals(2683, stream!!.format.kbps)
        assertEquals(24, stream.format.bitDepth)
        assertEquals(96_000, stream.format.sampleRateHz)
    }

    @Test
    fun `a host that ignores Range is measured from its full length`() = runBlocking {
        HiResMonochromeBackend.memoizeOrigin("m:782", HiResMonochromeBackend.Origin("782", 30_000))
        val file = flacHead(44_100, 16) + ByteArray(4 * 1024 * 1024)
        routes["/track/782"] = MockResponse().setResponseCode(200).setBody(Buffer().write(file))
        val stream = source().stream("m:782", StreamRequest.Lossless)
        assertNotNull(stream)
        assertEquals(1118, stream!!.format.kbps)
        assertEquals(16, stream.format.bitDepth)
    }

    @Test
    fun `saved mirrors drop dead hosts, malformed entries and duplicates`() {
        val saved = listOf(
            " tracks.example.org/ ",
            "https://monochrome.tf",
            "eu-central.monochrome.tf",
            "https://lossless.wtf/",
            "http://my.host:8080",
            "not a url",
            "",
            "https://tracks.example.org",
        )
        assertEquals(
            listOf("https://tracks.example.org", "http://my.host:8080"),
            HiResMonochromeBackend.normalizeServers(saved),
        )
    }

    @Test
    fun `origins survive any instance`() = runBlocking {
        route("/search/tracks", catalogueJson())
        val row = source().search("Creepin", limit = 5).single()
        val packed = SourceRegistry.parseTrackKey(row.videoId)?.second
        assertNotNull(packed)
        // A rebuilt instance (cold memo) still resolves it: origins live on
        // the backend object, not the source.
        assertNotNull(HiResMonochromeBackend.originOf(packed!!))
    }

    @Test
    fun `origins survive restart and cache clearing`() {
        HiResMonochromeBackend.clearOrigins()
        val origin = HiResMonochromeBackend.originOf("m:999888")
        assertNotNull(origin)
        assertEquals("999888", origin?.id)
        assertNull(origin?.durationMs)
    }

    @Test
    fun `hasModifier respects word boundaries and ignores embedded substrings`() {
        // Words containing modifier substrings must NOT be treated as modifiers
        assertTrue(!HiResMonochromeBackend.hasModifier("Alive"))
        assertTrue(!HiResMonochromeBackend.hasModifier("Demons"))
        assertTrue(!HiResMonochromeBackend.hasModifier("Credit"))
        assertTrue(!HiResMonochromeBackend.hasModifier("Recovery"))
        assertTrue(!HiResMonochromeBackend.hasModifier("Delivery"))

        // Genuine modifiers MUST match
        assertTrue(HiResMonochromeBackend.hasModifier("Creepin (Remix)"))
        assertTrue(HiResMonochromeBackend.hasModifier("Song (Live at Wembley)"))
        assertTrue(HiResMonochromeBackend.hasModifier("Acoustic Version"))
        assertTrue(HiResMonochromeBackend.hasModifier("Track - Demo"))
        assertTrue(HiResMonochromeBackend.hasModifier("Someone - Karaoke"))
    }

    @Test
    fun `health is ok when the catalogue answers`() = runBlocking {
        route("/search/tracks", """{"tracks":[]}""")
        assertTrue(source().health().isOk)
    }

    @Test
    fun `health is unreachable when the catalogue is down`() = runBlocking {
        route("/search/tracks", "error", 500)
        assertTrue(!source().health().isOk)
    }

    @Test
    fun `health is unreachable when the host answers something other than the catalogue`() = runBlocking {
        route("/search/tracks", "<!doctype html><html><body>app shell</body></html>")
        assertTrue(!source().health().isOk)
        route("/search/tracks", """{"detail":"Not Found"}""")
        assertTrue(!source().health().isOk)
    }

    @Test
    fun `kind carries the branded display name`() {
        assertEquals("BitChord Hi-Res Lossless Addon", SourceRegistry.HIRES_DISPLAY_NAME)
        assertEquals(SourceKind.HIRES, source().kind)
    }

    @Test
    fun `parseFlacStreamInfo extracts exact bit depth and sample rate`() {
        val bytes = ByteArray(42)
        // "fLaC" magic bytes
        bytes[0] = 0x66
        bytes[1] = 0x4C
        bytes[2] = 0x61
        bytes[3] = 0x43

        // 96000 Hz = 0x17700 (20 bits):
        // b18 = 0x17, b19 = 0x70, b20 upper 4 bits = 0x0
        bytes[18] = 0x17
        bytes[19] = 0x70
        // 24 bits per sample: bitsPerSample - 1 = 23 = 0x17 (5 bits: 1 bit at b20 bit 0, 4 bits at b21 upper)
        // b20 bit 0 = 1, b21 upper 4 bits = 0x7
        bytes[20] = 0x01
        bytes[21] = 0x70.toByte()

        val info = HiResMonochromeBackend.parseFlacStreamInfo(bytes)
        assertNotNull(info)
        assertEquals(96_000, info!!.sampleRateHz)
        assertEquals(24, info.bitDepth)

        // Too short to reach the figures: refused, not guessed at.
        assertNull(HiResMonochromeBackend.parseFlacStreamInfo(bytes.copyOf(12)))

        // Invalid magic bytes returns null
        bytes[0] = 0x00
        assertNull(HiResMonochromeBackend.parseFlacStreamInfo(bytes))
    }

    /** The first 42 bytes of an MP4, the way the catalogue serves its AAC releases. */
    private fun mp4Head(): ByteArray {
        val bytes = ByteArray(42)
        bytes[3] = 0x1c
        "ftypisom".forEachIndexed { i, c -> bytes[4 + i] = c.code.toByte() }
        return bytes
    }

    private fun requestsTo(path: String): Int = synchronized(seen) {
        seen.count { it.requestUrl?.encodedPath == path }
    }

    @Test
    fun `a refused release falls through to another release of the same recording`() = runBlocking {
        route(
            "/search/tracks",
            """{"tracks":[
                {"id":"901","title":"Get Lucky","artistNames":["Daft Punk"],"duration":369626,"isrc":"USQX91300108","playable":true},
                {"id":"902","title":"Get Lucky","artistNames":["Daft Punk"],"duration":369614,"isrc":"usqx91300108","playable":true}
            ]}""",
        )
        // The first release is AAC in MP4, as the live catalogue serves some.
        routes["/track/901"] = partial(mp4Head(), from = 0, total = "14868756")
        routes["/track/902"] = partial(flacHead(44_100, 16), from = 0, total = "41000000")
        val src = source()
        val rows = src.search("Get Lucky", limit = 5)
        assertEquals(2, rows.size)
        val stream = src.stream(innerId(rows[0].videoId), StreamRequest.Lossless)
        assertNotNull(stream)
        assertTrue(stream!!.url.endsWith("/track/902"))
        assertEquals("flac", stream.format.codec)
        assertEquals(16, stream.format.bitDepth)
    }

    @Test
    fun `a file refused once is not asked for again until the memory runs out`() = runBlocking {
        routes["/track/903"] = partial(mp4Head(), from = 0, total = "14868756")
        assertNull(source().stream("m:903", StreamRequest.Lossless))
        assertNull(source().stream("m:903", StreamRequest.Lossless))
        assertEquals(1, requestsTo("/track/903"))
        val now = System.currentTimeMillis()
        HiResMonochromeBackend.clock = { now + 31 * 60_000L }
        assertNull(source().stream("m:903", StreamRequest.Lossless))
        assertEquals(2, requestsTo("/track/903"))
    }

    @Test
    fun `a host that turns the client away is not asked for the other releases`() = runBlocking {
        HiResMonochromeBackend.memoizeOrigin(
            "m:904",
            HiResMonochromeBackend.Origin("904", 200_000, alternates = listOf("905")),
        )
        routes["/track/904"] = MockResponse().setResponseCode(403)
        routes["/track/905"] = partial(flacHead(44_100, 16), from = 0, total = "41000000")
        assertNull(source().stream("m:904", StreamRequest.Lossless))
        assertEquals(0, requestsTo("/track/905"))
        assertTrue(HiResMonochromeBackend.isDown(server.url("/").toString().trimEnd('/')))
    }

    @Test
    fun `a failing host is passed over until its wait is up`() = runBlocking {
        val down = MockWebServer()
        down.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(503)
        }
        down.start()
        try {
            val downBase = down.url("/").toString().trimEnd('/')
            val upBase = server.url("/").toString().trimEnd('/')
            HiResMonochromeBackend.basesOverride = listOf(downBase, upBase)
            route("/search/tracks", catalogueJson())
            assertEquals(1, source().search("Creepin", limit = 5).size)
            assertEquals(1, down.requestCount)
            assertEquals(listOf(upBase), HiResMonochromeBackend.getCandidateBases())
            assertEquals(1, source().search("Creepin", limit = 5).size)
            assertEquals(1, down.requestCount)
            val now = System.currentTimeMillis()
            HiResMonochromeBackend.clock = { now + 11 * 60_000L }
            assertEquals(listOf(upBase, downBase), HiResMonochromeBackend.getCandidateBases())
        } finally {
            down.shutdown()
        }
    }

    @Test
    fun `when every host has failed they are all still tried`() = runBlocking {
        route("/search/tracks", "error", 500)
        assertTrue(source().search("Creepin", limit = 5).isEmpty())
        assertTrue(source().search("Creepin", limit = 5).isEmpty())
        assertEquals(2, requestsTo("/search/tracks"))
    }

    @Test
    fun `same recording means same ISRC and length`() {
        fun row(id: String, isrc: String?, duration: Long?, playable: Boolean? = true) =
            HiResMonochromeBackend.MonoTrack(id = id, title = "Song", isrc = isrc, durationMs = duration, playable = playable)
        val asked = row("a", "USQX91300108", 200_000)
        val rows = listOf(
            asked,
            row("b", "usqx91300108", 201_500),
            row("c", "USQX91300108", 260_000), // same code, another length: not this recording
            row("d", "GBAYE0000001", 200_000),
            row("e", "USQX91300108", null),
            row("f", "USQX91300108", 200_000, playable = false),
        )
        assertEquals(listOf("b", "e"), HiResMonochromeBackend.sameRecording(asked, rows))
        assertTrue(HiResMonochromeBackend.sameRecording(row("x", null, 200_000), rows).isEmpty())
    }

    @Test
    fun `a site link is read for the server its scripts name`() = runBlocking {
        routes["/"] = MockResponse().setBody(
            """<!doctype html><html><head>""" +
                """<script type="module" crossorigin src="/assets/index-abc.js"></script>""" +
                """<script src="https://cdn.example.org/lib.js"></script></head></html>""",
        )
        routes["/assets/index-abc.js"] = MockResponse().setBody(
            """const a="https://fonts.googleapis.com",b="https://tracks.example.test/search",c="https://canvas-relay.example.dev";""",
        )
        val site = server.url("/").toString()
        val asked = mutableListOf<String>()
        val found = HiResMonochromeBackend.discoverServer(site) { asked += it; it == "https://tracks.example.test" }
        assertEquals("https://tracks.example.test", found)
        // The site itself, then the one tracks. link its script names.
        assertEquals(listOf(site.trimEnd('/'), "https://tracks.example.test"), asked)
        assertEquals(1, requestsTo("/assets/index-abc.js"))
    }

    @Test
    fun `a link that is a server is kept without reading any page`() = runBlocking {
        val found = HiResMonochromeBackend.discoverServer(" tracks.example.test/ ") { it == "https://tracks.example.test" }
        assertEquals("https://tracks.example.test", found)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a site with no server in its scripts gives nothing`() = runBlocking {
        routes["/"] = MockResponse().setBody("""<html><script src="/app.js"></script></html>""")
        routes["/app.js"] = MockResponse().setBody("""fetch("https://api.example.org/v1")""")
        assertNull(HiResMonochromeBackend.discoverServer(server.url("/").toString()) { false })
    }

    @Test
    fun `only the site's own scripts are read, and conductor or tracks servers kept from them`() {
        val site = server.url("/")
        assertEquals(
            listOf(
                site.resolve("/assets/a.js").toString(),
                site.resolve("/b.js").toString(),
                site.resolve("/assets/preload.js").toString(),
            ),
            HiResMonochromeBackend.scriptSources(
                """<script src="/assets/a.js"></script><SCRIPT type="module" src='b.js'></SCRIPT>""" +
                    """<link rel="modulepreload" href="/assets/preload.js">""" +
                    """<script src="https://cdn.example.org/c.js"></script><script src="/assets/a.js"></script>""",
                site,
            ),
        )
        assertEquals(
            listOf("https://conductor.example.test", "https://tracks.example.test"),
            HiResMonochromeBackend.serverLinksIn(
                """"https://fonts.googleapis.com","https://TRACKS.example.test/x",""" +
                    """"https://conductor.example.test/api","https://tracks.monochrome.tf","https://tracks.example.test"""",
            ),
        )
    }

    @Test
    fun `conductor v2 searches artists array, plays relative v2 stream, and reports ok`() = runBlocking {
        HiResMonochromeBackend.runReport = { block -> block() }
        route(
            "/catalog/search/tracks",
            """{"tracks":[
                {"id":"","trackId":"x:CvYk8qA7","title":"Eastside",
                 "artists":[{"artistId":"a1","displayName":"benny blanco","name":"benny"}],
                 "duration":170770,"albumTitle":"FRIENDS KEEP SECRETS","isrc":"USUM71809132","playable":true}
            ]}""".trimIndent(),
        )
        route(
            "/v2/play/x%3ACvYk8qA7",
            """{"url":"/cdn/eastside.flac?token=sig","rid":"rid-1"}""",
        )
        routes["/cdn/eastside.flac"] = partial(flacHead(44_100, 24), from = 0, total = "32000000")
        routes["POST /v2/report/rid-1"] = MockResponse().setResponseCode(204)

        val src = source()
        val songs = src.search("Eastside", limit = 5)
        assertEquals(1, songs.size)
        assertEquals("benny blanco", songs[0].artist)

        val trackId = innerId(songs[0].videoId)
        val stream = src.stream(trackId, StreamRequest.Lossless)
        assertNotNull(stream)
        assertTrue(stream!!.url.endsWith("/cdn/eastside.flac?token=sig"))
        assertEquals(24, stream.format.bitDepth)
        assertEquals(44_100, stream.format.sampleRateHz)

        val reports = synchronized(seen) {
            seen.filter { it.method == "POST" && it.requestUrl?.encodedPath == "/v2/report/rid-1" }
        }
        assertEquals(1, reports.size)
        val reportBody = reports.single().body.readUtf8()
        assertTrue(reportBody.contains(""""ok":true"""))
        assertTrue(reportBody.contains(""""lossless":true"""))
    }

    @Test
    fun `conductor v2 reports failure and fails over using failed rid`() = runBlocking {
        HiResMonochromeBackend.runReport = { block -> block() }
        val base = server.url("/").toString().trimEnd('/')
        HiResMonochromeBackend.setHostKindForTests(base, HiResMonochromeBackend.Kind.CONDUCTOR)
        HiResMonochromeBackend.memoizeOrigin("m:x:track1", HiResMonochromeBackend.Origin("x:track1", 200_000))

        // First /v2/play serves MP4 (not FLAC); second with failed=rid-bad serves real FLAC.
        routes["GET /v2/play/x%3Atrack1?q=lossless"] = MockResponse()
            .setBody("""{"url":"$base/cdn/bad.mp4","rid":"rid-bad"}""")
        routes["GET /v2/play/x%3Atrack1?q=lossless&failed=rid-bad"] = MockResponse()
            .setBody("""{"url":"$base/cdn/good.flac","rid":"rid-good"}""")
        routes["/cdn/bad.mp4"] = partial(mp4Head(), from = 0, total = "12000000")
        routes["/cdn/good.flac"] = partial(flacHead(48_000, 24), from = 0, total = "40000000")
        routes["POST /v2/report/rid-bad"] = MockResponse().setResponseCode(204)
        routes["POST /v2/report/rid-good"] = MockResponse().setResponseCode(204)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(seen) { seen += request }
                val path = request.requestUrl?.encodedPath.orEmpty()
                val query = request.requestUrl?.encodedQuery
                val fullKey = if (query != null) "${request.method} $path?$query" else "${request.method} $path"
                return routes[fullKey]
                    ?: routes["${request.method} $path"]
                    ?: routes[path]
                    ?: MockResponse().setResponseCode(404)
            }
        }

        val stream = source().stream("m:x:track1", StreamRequest.Lossless)
        assertNotNull(stream)
        assertTrue(stream!!.url.endsWith("/cdn/good.flac"))

        val badReport = synchronized(seen) {
            seen.firstOrNull { it.method == "POST" && it.requestUrl?.encodedPath == "/v2/report/rid-bad" }
        }
        assertNotNull(badReport)
        val badBody = badReport!!.body.readUtf8()
        assertTrue(badBody.contains(""""ok":false"""))
        assertTrue(badBody.contains(""""lossless":false"""))
    }

    @Test
    fun `conductor 429 retry-after respects cooldown window before retrying`() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        var nowMs = 1_000_000L
        HiResMonochromeBackend.clock = { nowMs }
        routes["/catalog/search/tracks"] = MockResponse()
            .setResponseCode(429)
            .setHeader("Retry-After", "15")
            .setBody("""{"retryAfter":15}""")

        assertTrue(source().search("Creepin", limit = 5).isEmpty())
        assertEquals(1, requestsTo("/catalog/search/tracks"))

        // Inside 15s cooldown: skipped without hitting the server again.
        nowMs += 10_000L
        assertTrue(source().search("Creepin", limit = 5).isEmpty())
        assertEquals(1, requestsTo("/catalog/search/tracks"))

        // After 15s cooldown elapses: retries normally.
        nowMs += 6_000L
        route("/catalog/search/tracks", catalogueJson())
        assertEquals(1, source().search("Creepin", limit = 5).size)
        assertEquals(2, requestsTo("/catalog/search/tracks"))
    }
}

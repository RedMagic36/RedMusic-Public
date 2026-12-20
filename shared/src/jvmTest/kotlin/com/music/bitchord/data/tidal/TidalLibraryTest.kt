package com.music.bitchord.data.tidal

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TidalLibraryTest {

    private val encoder = Base64.getUrlEncoder().withoutPadding()

    private fun jwtWithClaims(claimsJson: String): String {
        val header = encoder.encodeToString("""{"alg":"RS256"}""".toByteArray())
        val body = encoder.encodeToString(claimsJson.toByteArray())
        return "$header.$body.signature-padding-123456"
    }

    @AfterTest
    fun tearDown() {
        TidalLibrary.resetForTests()
    }

    @Test
    fun constantsAndPrefixesMatchExpectedRoutes() {
        assertEquals("tidal:playlist:", TIDAL_PAGE_PREFIX)
        assertEquals("tidal:favorites", TidalLibrary.LIKED_ID)
        assertTrue(TIDAL_PENDING_PREFIX.startsWith("tidal"))
        assertTrue(TIDAL_MISSING_PREFIX.startsWith("tidal"))
    }

    @Test
    fun tidalPlaylistInstantiation() {
        val playlist = TidalPlaylist(
            id = "uuid-1234",
            name = "My Chill Mix",
            owner = "Tester",
            imageUrl = "https://resources.tidal.com/images/123/640x640.jpg",
            trackCount = 42,
            isLiked = false,
        )
        assertEquals("uuid-1234", playlist.id)
        assertEquals("My Chill Mix", playlist.name)
        assertEquals(42, playlist.trackCount)
    }

    @Test
    fun tidalTrackInstantiation() {
        val track = TidalTrack(
            id = "t-999",
            title = "Midnight Drive",
            artist = "Synthesizer",
            album = "Retrowave",
            durationMs = 210000,
            imageUrl = "https://resources.tidal.com/images/cover/640x640.jpg",
        )
        assertEquals("t-999", track.id)
        assertEquals("Midnight Drive", track.title)
        assertEquals(210000, track.durationMs)
    }

    @Test
    fun jwtUserParsesUidAndSubClaims() {
        val withUid = jwtWithClaims("""{"uid":123456,"cc":"GB"}""")
        assertEquals("123456" to "GB", TidalLibrary.jwtUser(withUid))

        val withSub = jwtWithClaims("""{"sub":"998877"}""")
        assertEquals("998877" to null, TidalLibrary.jwtUser(withSub))

        val tooShort = "not.a.jwt"
        assertNull(TidalLibrary.jwtUser(tooShort))
    }

    @Test
    fun verifySessionFallsBackToUsersMeAndCountryProbeWhenSessionsBlocked() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                val country = request.requestUrl?.queryParameter("countryCode")
                return when (path) {
                    "/sessions" -> MockResponse().setResponseCode(403)
                    "/users/me" -> MockResponse().setResponseCode(200)
                        .setBody("""{"id":445566,"countryCode":null}""")
                    "/users/445566/playlists" -> if (country == "GB") {
                        MockResponse().setResponseCode(200).setBody("""{"items":[]}""")
                    } else {
                        MockResponse().setResponseCode(400)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            TidalLibrary.apiBaseOverride = server.url("/").toString().trimEnd('/')
            val opaqueToken = "opaque-token-without-jwt-segments-012345"
            val session = TidalLibrary.verifySession(opaqueToken)
            assertNotNull(session)
            assertEquals("445566", session.userId)
            assertEquals("GB", session.countryCode)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun verifySessionUsesSubClaimWhenSessionsFails() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                val country = request.requestUrl?.queryParameter("countryCode")
                return when (path) {
                    "/sessions" -> MockResponse().setResponseCode(401)
                    "/users/778899/playlists" -> if (country == "NO") {
                        MockResponse().setResponseCode(200).setBody("""{"items":[]}""")
                    } else {
                        MockResponse().setResponseCode(404)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            TidalLibrary.apiBaseOverride = server.url("/").toString().trimEnd('/')
            val jwt = jwtWithClaims("""{"sub":"778899"}""")
            val session = TidalLibrary.verifySession(jwt)
            assertNotNull(session)
            assertEquals("778899", session.userId)
            assertEquals("NO", session.countryCode)
        } finally {
            server.shutdown()
        }
    }
}

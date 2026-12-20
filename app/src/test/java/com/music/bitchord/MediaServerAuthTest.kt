package com.music.bitchord

import com.music.bitchord.data.Http
import com.music.bitchord.data.mediaserver.JellyfinAuth
import com.music.bitchord.data.mediaserver.ServerScope
import com.music.bitchord.data.mediaserver.SubsonicAuth
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MediaServerAuthTest {

    @After
    fun forgetLogins() {
        JellyfinAuth.signIn = null
        JellyfinAuth.update("", null, "", "")
        SubsonicAuth.update("", "", "", false)
    }

    @Test
    fun `a scope covers its own server and nothing else`() {
        val scope = ServerScope.of("music.example.com/jellyfin/")!!
        assertTrue(scope.covers("https://music.example.com/jellyfin/Audio/1/stream".toHttpUrl()))
        assertTrue(scope.covers("https://MUSIC.example.com/jellyfin".toHttpUrl()))
        assertFalse(scope.covers("http://music.example.com/jellyfin/Audio/1/stream".toHttpUrl()))
        assertFalse(scope.covers("https://music.example.com:8443/jellyfin/Audio/1".toHttpUrl()))
        assertFalse(scope.covers("https://music.example.com/jellyfinx/Audio/1".toHttpUrl()))
        assertFalse(scope.covers("https://music.example.com/other".toHttpUrl()))
        assertFalse(scope.covers("https://other.example.com/jellyfin/Audio/1".toHttpUrl()))

        val root = ServerScope.of("http://192.168.1.10:8096")!!
        assertTrue(root.covers("http://192.168.1.10:8096/Items/1/Images/Primary".toHttpUrl()))
        assertFalse(root.covers("http://192.168.1.10:8097/Items".toHttpUrl()))
    }

    @Test
    fun `addresses normalize to https without a trailing slash`() {
        assertEquals("", ServerScope.normalize("  "))
        assertEquals("https://nas:8096", ServerScope.normalize("nas:8096/"))
        assertEquals("http://nas:4533/navidrome", ServerScope.normalize(" http://nas:4533/navidrome/ "))
        assertNull(ServerScope.of(""))
        assertNull(ServerScope.of("not a url"))
    }

    @Test
    fun `the Jellyfin header has the documented shape`() {
        assertEquals(
            "MediaBrowser Client=\"Plonker\", Device=\"Android\", DeviceId=\"abc123\", Version=\"1.1\", Token=\"tok\"",
            JellyfinAuth.header(token = "tok", deviceId = "abc123", version = "1.1"),
        )
        // No token before signing in; values are URL-encoded so a space or a
        // quote can't break the header apart.
        assertEquals(
            "MediaBrowser Client=\"Plonker\", Device=\"Android\", DeviceId=\"abc123\", Version=\"1.1%20%22beta%22\"",
            JellyfinAuth.header(token = null, deviceId = "abc123", version = "1.1 \"beta\""),
        )
    }

    @Test
    fun `the Subsonic token matches the API documentation's example`() {
        // subsonic.org/pages/api.jsp: password "sesame", salt "c19b2d".
        assertEquals("26719a1196d2a940705a59634eb18eab", SubsonicAuth.token("sesame", "c19b2d"))
    }

    @Test
    fun `signing replaces any login already on the address`() {
        val url = "https://nas/rest/stream.view?id=7&u=mallory&t=x&s=y&format=raw".toHttpUrl()
        val signed = SubsonicAuth.sign(url, "alice", "sesame", plain = false, salt = "c19b2d")
        assertEquals("alice", signed.queryParameter("u"))
        assertEquals(listOf("alice"), signed.queryParameterValues("u"))
        assertEquals("26719a1196d2a940705a59634eb18eab", signed.queryParameter("t"))
        assertEquals("c19b2d", signed.queryParameter("s"))
        assertEquals(SubsonicAuth.API_VERSION, signed.queryParameter("v"))
        assertEquals(SubsonicAuth.CLIENT, signed.queryParameter("c"))
        assertEquals("7", signed.queryParameter("id"))
        assertEquals("raw", signed.queryParameter("format"))
        assertNull(signed.queryParameter("p"))

        val plain = SubsonicAuth.sign(url, "alice", "sesame", plain = true)
        assertEquals("enc:736573616d65", plain.queryParameter("p"))
        assertNull(plain.queryParameter("t"))
        assertNull(plain.queryParameter("s"))
    }

    @Test
    fun `Jellyfin requests get the token, other servers never do`() {
        MockWebServer().use { jellyfin ->
            MockWebServer().use { stranger ->
                jellyfin.start()
                stranger.start()
                JellyfinAuth.update(jellyfin.url("/").toString(), "tok", "dev1", "1.0")

                jellyfin.enqueue(MockResponse().setResponseCode(200))
                get(jellyfin.url("/Audio/abc/stream?static=true").toString())
                val header = jellyfin.takeRequest().getHeader("Authorization")
                assertNotNull(header)
                assertTrue(header!!.startsWith("MediaBrowser "))
                assertTrue(header.contains("Token=\"tok\""))
                assertTrue(header.contains("DeviceId=\"dev1\""))

                stranger.enqueue(MockResponse().setResponseCode(200))
                get(stranger.url("/Audio/abc/stream").toString())
                assertNull(stranger.takeRequest().getHeader("Authorization"))

                // A request that brings its own login keeps it.
                jellyfin.enqueue(MockResponse().setResponseCode(200))
                Http.client.newCall(
                    Request.Builder().url(jellyfin.url("/Users/AuthenticateByName"))
                        .header("Authorization", "MediaBrowser Client=\"x\"").build(),
                ).execute().close()
                assertEquals("MediaBrowser Client=\"x\"", jellyfin.takeRequest().getHeader("Authorization"))
            }
        }
    }

    @Test
    fun `a refused Jellyfin token signs in again once and retries`() {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/").toString()
            JellyfinAuth.update(base, "old", "dev1", "1.0")
            var signIns = 0
            JellyfinAuth.signIn = {
                signIns++
                JellyfinAuth.update(base, "fresh", "dev1", "1.0")
                "fresh"
            }
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            assertEquals(200, get(server.url("/Audio/abc/stream").toString()))
            assertTrue(server.takeRequest().getHeader("Authorization")!!.contains("Token=\"old\""))
            assertTrue(server.takeRequest().getHeader("Authorization")!!.contains("Token=\"fresh\""))
            assertEquals(1, signIns)
        }
    }

    @Test
    fun `a missing Jellyfin token signs in before the request`() {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/").toString()
            JellyfinAuth.update(base, null, "dev1", "1.0")
            JellyfinAuth.signIn = {
                JellyfinAuth.update(base, "fresh", "dev1", "1.0")
                "fresh"
            }
            server.enqueue(MockResponse().setResponseCode(200))
            assertEquals(200, get(server.url("/Items/1/Images/Primary").toString()))
            assertTrue(server.takeRequest().getHeader("Authorization")!!.contains("Token=\"fresh\""))
        }
    }

    @Test
    fun `a failed sign-in is remembered for a while instead of retried by every request`() {
        JellyfinAuth.update("https://jf.example.com", null, "dev1", "1.0")
        var signIns = 0
        val refusal = java.io.IOException("Wrong username or password")
        JellyfinAuth.signIn = {
            signIns++
            throw refusal
        }
        for (attempt in 0 until 3) {
            try {
                JellyfinAuth.refresh(stale = null, now = 1_000L + attempt)
                fail("expected the refusal")
            } catch (e: java.io.IOException) {
                assertSame(refusal, e)
            }
        }
        assertEquals(1, signIns)
        runCatching { JellyfinAuth.refresh(stale = null, now = 1_000L + JellyfinAuth.RETRY_AFTER_MS) }
        assertEquals(2, signIns)
        // Saving new details clears the memory at once.
        JellyfinAuth.update("https://jf.example.com", null, "dev1", "1.0")
        runCatching { JellyfinAuth.refresh(stale = null, now = 1_001L + JellyfinAuth.RETRY_AFTER_MS) }
        assertEquals(3, signIns)
    }

    @Test
    fun `refresh hands back a token someone else already renewed`() {
        JellyfinAuth.update("https://jf.example.com", "new", "dev1", "1.0")
        JellyfinAuth.signIn = { fail("should not sign in"); "" }
        assertEquals("new", JellyfinAuth.refresh(stale = "old"))
        assertEquals("new", JellyfinAuth.refresh(stale = null))
    }

    @Test
    fun `Subsonic API requests are signed and nothing else is`() {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/navidrome").toString()
            SubsonicAuth.update(base, "alice", "sesame", false)

            server.enqueue(MockResponse().setResponseCode(200))
            get(server.url("/navidrome/rest/stream.view?id=7&format=raw").toString())
            val signed = server.takeRequest().requestUrl!!
            assertEquals("alice", signed.queryParameter("u"))
            assertEquals(SubsonicAuth.token("sesame", signed.queryParameter("s")!!), signed.queryParameter("t"))
            assertEquals("7", signed.queryParameter("id"))

            server.enqueue(MockResponse().setResponseCode(200))
            get(server.url("/navidrome/app/index.html").toString())
            assertNull(server.takeRequest().requestUrl!!.queryParameter("u"))

            server.enqueue(MockResponse().setResponseCode(200))
            get(server.url("/rest/stream.view?id=7").toString())
            assertNull(server.takeRequest().requestUrl!!.queryParameter("u"))
        }
    }

    @Test
    fun `the plain-password fallback is used once the server asked for it`() {
        MockWebServer().use { server ->
            server.start()
            SubsonicAuth.update(server.url("/").toString(), "alice", "sesame", true)
            server.enqueue(MockResponse().setResponseCode(200))
            get(server.url("/rest/getCoverArt.view?id=al-1&size=600").toString())
            val signed = server.takeRequest().requestUrl!!
            assertEquals("enc:736573616d65", signed.queryParameter("p"))
            assertNull(signed.queryParameter("t"))
        }
    }

    private fun get(url: String): Int =
        Http.client.newCall(Request.Builder().url(url).build()).execute().use { it.code }
}

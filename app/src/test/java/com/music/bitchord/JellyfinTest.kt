package com.music.bitchord

import com.music.bitchord.data.jellyfin.JellyfinClient
import com.music.bitchord.data.jellyfin.JellyfinConfig
import com.music.bitchord.data.jellyfin.JellyfinException
import com.music.bitchord.data.mediaserver.JellyfinAuth
import com.music.bitchord.data.model.PlaybackSourceType
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JellyfinTest {

    @After
    fun forgetSession() {
        JellyfinAuth.signIn = null
        JellyfinAuth.update("", null, "", "")
    }

    @Test
    fun `configuration needs an address and a username`() {
        assertFalse(JellyfinConfig.isConfigured("", "alice"))
        assertFalse(JellyfinConfig.isConfigured("jellyfin.example.com", " "))
        assertFalse(JellyfinConfig.isConfigured("not a url", "alice"))
        assertTrue(JellyfinConfig.isConfigured("jellyfin.example.com", "alice"))
    }

    @Test
    fun `tracks map with their tags, cover and original stream`() {
        val page = JellyfinConfig.parsePage(PAGE, "https://jf.example.com/")
        assertEquals(3, page.itemCount)
        assertEquals(40, page.total)
        assertEquals(2, page.songs.size)

        val first = page.songs[0]
        assertEquals("jellyfin:a1", first.videoId)
        assertEquals("Hounds of Love", first.title)
        assertEquals("Kate Bush, The Fairlight", first.artist)
        assertEquals("Hounds of Love", first.albumName)
        assertEquals(2, first.trackNumber)
        assertEquals("3:02", first.durationText)
        assertEquals("https://jf.example.com/Audio/a1/stream?static=true", first.localUri)
        assertEquals(
            "https://jf.example.com/Items/al1/Images/Primary?maxHeight=600&quality=90&tag=t9",
            first.thumbnailUrl,
        )
        assertEquals(JellyfinConfig.SOURCE, first.playbackSource)
        assertEquals(PlaybackSourceType.BROWSE, first.playbackSourceType)
        assertEquals(JellyfinConfig.BROWSE_ID, first.playbackSourceId)

        // Its own picture beats the album's; no artists falls back to the album artist.
        val second = page.songs[1]
        assertEquals("https://jf.example.com/Items/b2/Images/Primary?maxHeight=600&quality=90&tag=own", second.thumbnailUrl)
        assertEquals("Unknown Pleasures Band", second.artist)
        assertNull(second.trackNumber)
        assertNull(second.durationText)
    }

    @Test
    fun `durations read Jellyfin ticks`() {
        assertEquals("0:01", JellyfinConfig.durationText(10_000_000L))
        assertEquals("61:05", JellyfinConfig.durationText(36_650_000_000L))
        assertNull(JellyfinConfig.durationText(0L))
        assertNull(JellyfinConfig.durationText(null))
    }

    @Test
    fun `each install and account signs in as its own device`() {
        val id = JellyfinConfig.deviceId("install-1", "alice")
        assertEquals(32, id.length)
        assertTrue(id.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(id, JellyfinConfig.deviceId("install-1", " Alice "))
        assertNotEquals(id, JellyfinConfig.deviceId("install-2", "alice"))
        assertNotEquals(id, JellyfinConfig.deviceId("install-1", "bob"))
    }

    @Test
    fun `signing in sends the login and reads the session`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody("""{"AccessToken":"tok","ServerId":"s","User":{"Id":"u1","Name":"alice"}}"""),
            )
            val session = JellyfinClient.authenticate(server.url("/jf/").toString(), "alice", "pw", "dev1", "1.0")
            assertEquals(JellyfinClient.Session("u1", "tok"), session)

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/jf/Users/AuthenticateByName", request.path)
            val body = request.body.readUtf8()
            assertTrue(body, body.contains("\"Username\":\"alice\""))
            assertTrue(body, body.contains("\"Pw\":\"pw\""))
            val header = request.getHeader("Authorization")!!
            assertTrue(header.contains("DeviceId=\"dev1\""))
            assertFalse(header.contains("Token="))
        }
    }

    @Test
    fun `a refused or strange sign-in says why`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(401))
            assertFailsWith("Wrong username or password") {
                JellyfinClient.authenticate(server.url("/").toString(), "alice", "nope", "dev1", "1.0")
            }
            server.enqueue(MockResponse().setResponseCode(200).setBody("<html>router login</html>"))
            assertFailsWith("Not a Jellyfin server") {
                JellyfinClient.authenticate(server.url("/").toString(), "alice", "pw", "dev1", "1.0")
            }
        }
    }

    @Test
    fun `the connection test signs a throwaway session in and out`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"AccessToken":"t2","User":{"Id":"u1"}}"""))
            server.enqueue(MockResponse().setResponseCode(204))
            val result = JellyfinClient.testConnection(server.url("/").toString(), "alice", "pw", "dev1", "1.0")
            assertTrue(result.isSuccess)
            val signIn = server.takeRequest()
            assertTrue(signIn.getHeader("Authorization")!!.contains("DeviceId=\"dev1-test\""))
            val signOut = server.takeRequest()
            assertEquals("/Sessions/Logout", signOut.path)
            assertTrue(signOut.getHeader("Authorization")!!.contains("Token=\"t2\""))
            assertTrue(signOut.getHeader("Authorization")!!.contains("DeviceId=\"dev1-test\""))
        }
    }

    @Test
    fun `the library is read a page at a time with the saved token`() {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/").toString()
            JellyfinAuth.update(base, "tok", "dev1", "1.0")
            server.enqueue(MockResponse().setResponseCode(200).setBody(items(total = 3, "x1", "x2")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(items(total = 3, "x3")))

            val songs = JellyfinClient.listSongs(base, "u1", pageSize = 2)
            assertEquals(listOf("jellyfin:x1", "jellyfin:x2", "jellyfin:x3"), songs.map { it.videoId })

            val first = server.takeRequest()
            val url = first.requestUrl!!
            assertEquals("/Items", url.encodedPath)
            assertEquals("u1", url.queryParameter("userId"))
            assertEquals("Audio", url.queryParameter("includeItemTypes"))
            assertEquals("true", url.queryParameter("recursive"))
            assertEquals("0", url.queryParameter("startIndex"))
            assertEquals("2", url.queryParameter("limit"))
            assertTrue(first.getHeader("Authorization")!!.contains("Token=\"tok\""))
            assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("startIndex"))
        }
    }

    @Test
    fun `a listing stops at the cap`() {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/").toString()
            JellyfinAuth.update(base, "tok", "dev1", "1.0")
            server.enqueue(MockResponse().setResponseCode(200).setBody(items(total = 9, "x1", "x2")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(items(total = 9, "x3")))
            val songs = JellyfinClient.listSongs(base, "u1", pageSize = 2, maxTracks = 3)
            assertEquals(3, songs.size)
            server.takeRequest()
            assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("limit"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `a listing the server refuses names the login`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(401))
            assertFailsWith("The server turned the saved login down. Check it under Sources.") {
                JellyfinClient.listSongs(server.url("/").toString(), "u1")
            }
        }
    }

    private fun items(total: Int, vararg ids: String): String =
        ids.joinToString(",", prefix = """{"TotalRecordCount":$total,"Items":[""", postfix = "]}") { id ->
            """{"Id":"$id","Name":"Song $id","Artists":["A"],"Album":"Al","RunTimeTicks":1800000000}"""
        }

    private fun assertFailsWith(message: String, block: () -> Unit) {
        try {
            block()
            fail("expected: $message")
        } catch (e: JellyfinException) {
            assertEquals(message, e.message)
        }
    }

    private companion object {
        val PAGE = """
            {
              "TotalRecordCount": 40,
              "Items": [
                {
                  "Id": "a1", "Name": "Hounds of Love", "Album": "Hounds of Love",
                  "Artists": ["Kate Bush", " The Fairlight "], "AlbumArtist": "Kate Bush",
                  "IndexNumber": 2, "RunTimeTicks": 1820000000,
                  "AlbumId": "al1", "AlbumPrimaryImageTag": "t9", "ImageTags": {}
                },
                {
                  "Id": "b2", "Name": "Disorder", "AlbumArtist": "Unknown Pleasures Band",
                  "Artists": [], "ImageTags": {"Primary": "own"}, "AlbumId": "al2", "AlbumPrimaryImageTag": "t2"
                },
                { "Name": "No id" }
              ]
            }
        """.trimIndent()
    }
}

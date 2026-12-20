package com.music.bitchord

import com.music.bitchord.data.mediaserver.SubsonicAuth
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.subsonic.SubsonicClient
import com.music.bitchord.data.subsonic.SubsonicConfig
import com.music.bitchord.data.subsonic.SubsonicException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SubsonicTest {

    @Test
    fun `configuration needs an address and a username`() {
        assertFalse(SubsonicConfig.isConfigured("", "alice"))
        assertFalse(SubsonicConfig.isConfigured("music.example.com", ""))
        assertTrue(SubsonicConfig.isConfigured("music.example.com", "alice"))
    }

    @Test
    fun `answers are unwrapped and errors keep the server's code`() {
        assertEquals("\"1.16.1\"", SubsonicConfig.response(ok())["version"].toString())
        try {
            SubsonicConfig.response(failed(40, "Wrong username or password"))
            fail()
        } catch (e: SubsonicException) {
            assertEquals(40, e.code)
            assertEquals("Wrong username or password", e.message)
        }
        try {
            SubsonicConfig.response("<html>not here</html>")
            fail()
        } catch (e: SubsonicException) {
            assertEquals("Not a Subsonic server", e.message)
        }
    }

    @Test
    fun `songs map with their tags, cover and original stream`() {
        val song = SubsonicConfig.songFor(
            Json.parseToJsonElement(
                """{"id":"tr-1","title":"Atmosphere","artist":"Joy Division","album":"Closer",
                   "track":7,"duration":250,"coverArt":"al-9","suffix":"flac"}""",
            ).jsonObject,
            "https://music.example.com/navidrome/",
        )!!
        assertEquals("subsonic:tr-1", song.videoId)
        assertEquals("Atmosphere", song.title)
        assertEquals("Joy Division", song.artist)
        assertEquals("Closer", song.albumName)
        assertEquals(7, song.trackNumber)
        assertEquals("4:10", song.durationText)
        assertEquals("https://music.example.com/navidrome/rest/stream.view?id=tr-1&format=raw", song.localUri)
        assertEquals("https://music.example.com/navidrome/rest/getCoverArt.view?id=al-9&size=600", song.thumbnailUrl)
        assertEquals(SubsonicConfig.SOURCE, song.playbackSource)
        assertEquals(PlaybackSourceType.BROWSE, song.playbackSourceType)
        assertEquals(SubsonicConfig.BROWSE_ID, song.playbackSourceId)
        // Nothing secret in what gets stored.
        assertFalse(song.localUri!!.contains("u="))
    }

    @Test
    fun `folders, videos and a lone song sent as an object are handled`() {
        val list = Json.parseToJsonElement(
            """[{"id":"d","title":"Folder","isDir":true},{"id":"v","title":"Clip","isVideo":true},{"id":"s","title":"Song"}]""",
        )
        assertEquals(listOf("subsonic:s"), SubsonicConfig.songs(list, "https://nas").map { it.videoId })
        val single = Json.parseToJsonElement("""{"id":"s","title":"Song"}""")
        assertEquals(listOf("subsonic:s"), SubsonicConfig.songs(single, "https://nas").map { it.videoId })
        assertEquals("Unknown Artist", SubsonicConfig.songs(single, "https://nas").single().artist)
        assertNull(SubsonicConfig.durationText(0))
    }

    @Test
    fun `ping is signed with a salted token`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(ok()))
            val result = SubsonicClient.testConnection(SubsonicClient.Login(server.url("/").toString(), "alice", "sesame"))
            assertTrue(result.isSuccess)
            val url = server.takeRequest().requestUrl!!
            assertEquals("/rest/ping.view", url.encodedPath)
            assertEquals("json", url.queryParameter("f"))
            assertEquals("alice", url.queryParameter("u"))
            assertEquals(SubsonicAuth.token("sesame", url.queryParameter("s")!!), url.queryParameter("t"))
            assertNull(url.queryParameter("p"))
        }
    }

    @Test
    fun `a server that refuses tokens is asked with the password instead`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(failed(41, "Token authentication not supported for LDAP users")))
            server.enqueue(MockResponse().setBody(ok()))
            var switched = false
            SubsonicClient.call(SubsonicClient.Login(server.url("/").toString(), "alice", "sesame"), "ping") { switched = true }
            assertTrue(switched)
            assertTrue(server.takeRequest().requestUrl!!.queryParameter("t") != null)
            assertEquals("enc:736573616d65", server.takeRequest().requestUrl!!.queryParameter("p"))
        }
    }

    @Test
    fun `the whole library comes from search3 a page at a time`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(search("a", "b")))
            server.enqueue(MockResponse().setBody(search("c")))
            val songs = SubsonicClient.listSongs(login(server), pageSize = 2)
            assertEquals(listOf("subsonic:a", "subsonic:b", "subsonic:c"), songs.map { it.videoId })
            val first = server.takeRequest().requestUrl!!
            assertEquals("/rest/search3.view", first.encodedPath)
            assertEquals("\"\"", first.queryParameter("query"))
            assertEquals("0", first.queryParameter("songOffset"))
            assertEquals("2", first.queryParameter("songCount"))
            assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("songOffset"))
        }
    }

    @Test
    fun `a server whose search finds nothing is walked album by album`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    return when (url.encodedPath) {
                        "/rest/search3.view" -> MockResponse().setBody(ok(""""searchResult3":{}"""))
                        "/rest/getAlbumList2.view" -> MockResponse().setBody(
                            ok(""""albumList2":{"album":[{"id":"al1","name":"One"},{"id":"al2","name":"Two"}]}"""),
                        )
                        "/rest/getAlbum.view" -> MockResponse().setBody(
                            when (url.queryParameter("id")) {
                                "al1" -> ok(""""album":{"id":"al1","song":[{"id":"s1","title":"One A"},{"id":"s2","title":"One B"}]}""")
                                else -> ok(""""album":{"id":"al2","song":{"id":"s3","title":"Two A"}}""")
                            },
                        )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val songs = SubsonicClient.listSongs(login(server))
            assertEquals(listOf("subsonic:s1", "subsonic:s2", "subsonic:s3"), songs.map { it.videoId })
        }
    }

    @Test
    fun `a refused login stops the listing instead of walking albums`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(failed(40, "Wrong username or password")))
            try {
                SubsonicClient.listSongs(login(server))
                fail()
            } catch (e: SubsonicException) {
                assertEquals(40, e.code)
            }
            assertEquals(1, server.requestCount)
        }
    }

    private fun login(server: MockWebServer) = SubsonicClient.Login(server.url("/").toString(), "alice", "sesame")

    private fun ok(extra: String = ""): String =
        """{"subsonic-response":{"status":"ok","version":"1.16.1"${if (extra.isEmpty()) "" else ",$extra"}}}"""

    private fun failed(code: Int, message: String): String =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}"""

    private fun search(vararg ids: String): String =
        ok(ids.joinToString(",", prefix = """"searchResult3":{"song":[""", postfix = "]}") { """{"id":"$it","title":"Song $it"}""" })
}

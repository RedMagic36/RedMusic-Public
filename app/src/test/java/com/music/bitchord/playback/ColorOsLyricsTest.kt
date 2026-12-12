package com.music.bitchord.playback

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lock-screen lyrics ColorOS and OxygenOS read out of the session's metadata.
 *
 * The cases are adapted from LastWave's
 * (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 */
class ColorOsLyricsTest {

    private val a = Song(videoId = "dQw4w9WgXcQ", title = "A \"song\"", artist = "歌手", thumbnailUrl = null)
    private val b = a.copy(videoId = "9bZkp7q19f0", title = "B")
    private val provider = "com.app.plonker"

    private fun fields(payload: String?): JsonObject = Json.parseToJsonElement(payload!!).jsonObject

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test
    fun `only OPPO, OnePlus and realme phones`() {
        listOf("OPPO", "OnePlus", "realme", "REALME").forEach {
            assertTrue(it, ColorOsLyrics.isSupportedDevice(it))
        }
        listOf("vivo", "iQOO", "samsung", "Google", "", null).forEach {
            assertFalse("$it", ColorOsLyrics.isSupportedDevice(it))
        }
    }

    @Test
    fun `a file on the phone is never named in the payload`() {
        listOf(
            "content://media/external/audio/media/42",
            "file:///storage/emulated/0/Music/private/song.flac",
        ).forEach { uri ->
            val song = a.copy(videoId = uri)
            val payload = ColorOsLyrics().payload(song, provider)!!
            assertFalse(payload, payload.contains("media/") || payload.contains("storage"))
            val key = ColorOsLyrics.keyOf(song)
            assertEquals(key, fields(payload).text("songId"))
            assertEquals(key, fields(payload).text("trackKey"))
            assertEquals(key, ColorOsLyrics.keyOf(song.copy(title = "Renamed")))
            assertNotEquals(key, ColorOsLyrics.keyOf(song.copy(videoId = uri + "2")))
        }
        assertEquals("dQw4w9WgXcQ", ColorOsLyrics.keyOf(a))
    }

    @Test
    fun `another track clears the lyrics and turns late ones away, even on coming back`() {
        val state = ColorOsLyrics()
        val first = state.select(a)!!
        assertTrue(state.accept(first, "[00:01.00]Old"))
        state.select(b)
        assertFalse(state.accept(first, "[00:01.00]Late"))
        assertEquals("true", fields(state.payload(b, provider)).text("noLyric"))

        val again = state.select(a)!!
        assertTrue(again.generation > first.generation)
        assertFalse(state.accept(first, "[00:01.00]Late"))
        assertEquals("true", fields(state.payload(a, provider)).text("noLyric"))

        assertTrue(state.clear())
        assertFalse(state.clear())
        assertNull(state.payload(null, provider))
    }

    @Test
    fun `the payload carries the sheet, and only a change counts as one`() {
        val state = ColorOsLyrics()
        val token = state.select(a)!!
        assertTrue(state.accept(token, "[00:01.00]歌词"))
        assertFalse(state.accept(token, "[00:01.00]歌词"))

        val payload = state.payload(a, provider)!!
        assertEquals(token, state.select(a.copy(thumbnailUrl = "https://example.invalid/new.jpg")))
        assertEquals(payload, state.payload(a, provider))
        val sent = fields(payload)
        assertEquals(a.title, sent.text("songName"))
        assertEquals(a.artist, sent.text("artist"))
        assertEquals("[00:01.00]歌词", sent.text("lyric"))
        assertEquals("false", sent.text("noLyric"))
        assertEquals("0", sent.text("lyricType"))
        assertEquals(provider, sent.text("provider"))

        assertTrue(state.accept(token, null))
        val cleared = state.payload(a, provider)!!
        assertEquals("true", fields(cleared).text("noLyric"))
        assertNotEquals(ColorOsLyrics.fingerprint(payload), ColorOsLyrics.fingerprint(cleared))
    }

    @Test
    fun `an oversized sheet is left out`() {
        val state = ColorOsLyrics()
        state.accept(state.select(a)!!, "x".repeat(ColorOsLyrics.MAX_LRC_CHARS + 1))
        assertEquals("true", fields(state.payload(a, provider)).text("noLyric"))
    }

    @Test
    fun `the sheet is the timed lines in order, without blank or untimed ones`() {
        assertEquals(
            "[00:01.00]First\n[00:02.00]Second",
            ColorOsLyrics.lrcOf(
                listOf(
                    LyricLine(timeMs = 2_000L, text = "Second"),
                    LyricLine(timeMs = -1L, text = "Untimed"),
                    LyricLine(timeMs = 1_000L, text = "First"),
                    LyricLine(timeMs = 3_000L, text = " "),
                ),
            ),
        )
        assertNull(ColorOsLyrics.lrcOf(listOf(LyricLine(timeMs = 0L, text = "Plain"))))
    }
}

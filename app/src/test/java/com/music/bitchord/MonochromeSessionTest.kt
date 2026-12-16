package com.music.bitchord

import com.music.bitchord.data.sources.MonochromeSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Monochrome's quick check: which hosts want a session, how it rides on a URL, and how its answer is read. */
class MonochromeSessionTest {

    @Test
    fun `only Monochrome's own hosts want a session`() {
        assertTrue(MonochromeSession.gates("https://conductor.monochrome.st/catalog/search/tracks?q=a"))
        assertTrue(MonochromeSession.gates("https://conductor.monochrome.st/v2/play/123"))
        assertTrue(MonochromeSession.gates("https://tracks.monochrome.st/track/123"))
        assertTrue(MonochromeSession.gates("https://search-api.monochrome.st/search/tracks?q=a"))
        assertFalse(MonochromeSession.gates("https://tracks.example.org/track/123"))
        assertFalse(MonochromeSession.gates("https://conductor.example.org/v2/play/123"))
        // The check page itself is on the site, not one of the API hosts.
        assertFalse(MonochromeSession.gates("https://monochrome.st/challenge"))
        assertFalse(MonochromeSession.gates("not a url"))
    }

    @Test
    fun `a session rides on the URL as s, and a blank one leaves it alone`() {
        val track = "https://tracks.monochrome.st/track/123"
        assertEquals(track, MonochromeSession.withSession(track, null))
        assertEquals(track, MonochromeSession.withSession(track, ""))
        assertEquals("$track?s=abc", MonochromeSession.withSession(track, "abc"))
        assertEquals(
            "https://tracks.monochrome.st/search/tracks?q=a&s=abc",
            MonochromeSession.withSession("https://tracks.monochrome.st/search/tracks?q=a", "abc"),
        )
        assertEquals("$track?s=a%2Bb%2Fc%3D", MonochromeSession.withSession(track, "a+b/c="))
    }

    @Test
    fun `a session is read with its end`() {
        assertEquals(
            MonochromeSession.Session("abc", 5_000L),
            MonochromeSession.parseSession("""{"session":"abc","expires":5000}""", now = 1_000L),
        )
    }

    @Test
    fun `no session back means none is needed for forty minutes`() {
        val now = 1_000L
        assertEquals(MonochromeSession.Session("", now + 40 * 60), MonochromeSession.parseSession("{}", now))
        assertEquals(
            MonochromeSession.Session("", now + 40 * 60),
            MonochromeSession.parseSession("""{"session":null,"expires":5000}""", now),
        )
    }

    @Test
    fun `a session without a future end gets the same forty minutes`() {
        val now = 10_000L
        assertEquals(
            MonochromeSession.Session("abc", now + 40 * 60),
            MonochromeSession.parseSession("""{"session":"abc","expires":9000}""", now),
        )
        assertEquals(
            MonochromeSession.Session("abc", now + 40 * 60),
            MonochromeSession.parseSession("""{"session":"abc"}""", now),
        )
    }

    @Test
    fun `an answer that isn't JSON is no session`() {
        assertNull(MonochromeSession.parseSession("<html>blocked</html>", now = 1_000L))
        assertNull(MonochromeSession.parseSession("[1,2]", now = 1_000L))
    }
}

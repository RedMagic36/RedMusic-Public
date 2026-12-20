package com.music.bitchord

import com.music.bitchord.data.scrobbling.LastFM
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Last.fm's web sign-in: waiting for the person to approve the token, and
 * reading Last.fm's own answer ahead of the HTTP status it came with.
 *
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LastfmSignInTest {

    private val approved = LastFM.Authentication(LastFM.Session(name = "listener", key = "sk", subscriber = 0))

    private fun refused(code: Int) = Result.failure<LastFM.Authentication>(LastFM.LastFmException(code, "no"))

    private var server: MockWebServer? = null

    @After
    fun tearDown() {
        server?.shutdown()
        LastFM.configure(endpoint = LastFM.DEFAULT_API_ENDPOINT, apiKey = "", secret = "", sessionKey = null)
    }

    /** Points [LastFM] at a local server that answers with [response]. */
    private fun lastfmAnswering(response: MockResponse) {
        val started = MockWebServer().apply {
            enqueue(response)
            start()
        }
        server = started
        LastFM.configure(endpoint = started.url("/2.0/").toString(), apiKey = "key", secret = "secret", sessionKey = null)
    }

    @Test
    fun `keeps asking until the token is approved`() = runTest {
        var asked = 0
        val result = LastFM.awaitSession("t", pollMs = 1) {
            asked++
            if (asked < 3) refused(LastFM.ERROR_TOKEN_UNAUTHORIZED) else Result.success(approved)
        }
        assertEquals(3, asked)
        assertEquals("sk", result.getOrThrow().session.key)
    }

    @Test
    fun `asks once a poll interval, starting at once`() = runTest {
        val askedAt = mutableListOf<Long>()
        LastFM.awaitSession("t", pollMs = 2_500) {
            askedAt += currentTime
            if (askedAt.size < 3) refused(LastFM.ERROR_TOKEN_UNAUTHORIZED) else Result.success(approved)
        }
        assertEquals(listOf(0L, 2_500L, 5_000L), askedAt)
    }

    @Test
    fun `a dropped connection while switching apps is not the end`() = runTest {
        var asked = 0
        val result = LastFM.awaitSession("t", pollMs = 1) {
            asked++
            if (asked == 1) Result.failure(IOException("offline")) else Result.success(approved)
        }
        assertEquals(2, asked)
        assertTrue(result.isSuccess)
    }

    @Test
    fun `an expired or rejected token stops at once`() = runTest {
        var asked = 0
        val result = LastFM.awaitSession("t", pollMs = 1) {
            asked++
            refused(LastFM.ERROR_TOKEN_EXPIRED)
        }
        assertEquals(1, asked)
        assertEquals(LastFM.ERROR_TOKEN_EXPIRED, (result.exceptionOrNull() as LastFM.LastFmException).code)
    }

    @Test
    fun `never approved gives up after the timeout, as expired`() = runTest {
        val result = LastFM.awaitSession("t", pollMs = 2_500, timeoutMs = 10 * 60_000L) {
            refused(LastFM.ERROR_TOKEN_UNAUTHORIZED)
        }
        assertEquals(LastFM.ERROR_TOKEN_EXPIRED, (result.exceptionOrNull() as LastFM.LastFmException).code)
        assertEquals(10 * 60_000L, currentTime)
    }

    @Test
    fun `which answers mean not yet`() {
        assertTrue(LastFM.isAwaitingApproval(refused(14)))
        assertTrue(LastFM.isAwaitingApproval(refused(8)))
        assertTrue(LastFM.isAwaitingApproval(refused(29)))
        assertTrue(LastFM.isAwaitingApproval(refused(503)))
        assertTrue(LastFM.isAwaitingApproval(Result.failure<Unit>(IOException("offline"))))
        assertFalse(LastFM.isAwaitingApproval(refused(4)))
        assertFalse(LastFM.isAwaitingApproval(refused(15)))
        assertFalse(LastFM.isAwaitingApproval(refused(33)))
        assertFalse(LastFM.isAwaitingApproval(Result.success(approved)))
    }

    @Test
    fun `an unapproved token reads as Last fm's code, not as HTTP 403`() {
        lastfmAnswering(
            MockResponse().setResponseCode(403)
                .setBody("""{"error":14,"message":"Unauthorized Token - This token has not been authorized"}"""),
        )
        val result = runBlocking { LastFM.getSession("t") }
        assertEquals(LastFM.ERROR_TOKEN_UNAUTHORIZED, (result.exceptionOrNull() as LastFM.LastFmException).code)
        assertTrue(LastFM.isAwaitingApproval(result))
    }

    @Test
    fun `a server error with no code of Last fm's keeps its HTTP status`() {
        lastfmAnswering(MockResponse().setResponseCode(503).setBody("<html>Service Unavailable</html>"))
        val result = runBlocking { LastFM.getSession("t") }
        assertEquals(503, (result.exceptionOrNull() as LastFM.LastFmException).code)
        assertTrue(LastFM.isAwaitingApproval(result))
    }

    @Test
    fun `an answer that only mentions error is still an answer`() {
        lastfmAnswering(MockResponse().setBody("""{"session":{"name":"error","key":"sk","subscriber":0}}"""))
        val result = runBlocking { LastFM.getSession("t") }
        assertEquals("error", result.getOrThrow().session.name)
    }
}

package com.music.bitchord.data

import com.music.bitchord.ui.tv.auth.PairingGate
import com.music.bitchord.ui.tv.auth.TvAuthServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of the sign-in server's paths belong to the phone remote. */
class TvAuthServerTest {

    @Test
    fun `the remote's page and its endpoints are the remote's`() {
        listOf("/remote", "/api/status", "/api/action", "/api/search", "/api/play").forEach {
            assertTrue(it, TvAuthServer.isRemotePath(it))
        }
    }

    @Test
    fun `sign-in is not`() {
        listOf("/", "/submit", "/remote-control", "/apis").forEach {
            assertFalse(it, TvAuthServer.isRemotePath(it))
        }
    }

    @Test
    fun `with nothing wired to it the remote is not offered`() {
        assertFalse(TvAuthServer.remoteAvailable)
    }

    @Test
    fun `a sign-in passes only with the code the TV shows`() {
        val gate = PairingGate("123456")
        assertEquals(PairingGate.Result.WRONG, gate.check(null))
        assertEquals(PairingGate.Result.WRONG, gate.check("654321"))
        assertEquals(PairingGate.Result.OK, gate.check("123456"))
        assertEquals(PairingGate.Result.OK, gate.check("123 456"))
    }

    @Test
    fun `five wrong codes lock it, even against the right one`() {
        val gate = PairingGate("123456")
        repeat(PairingGate.MAX_FAILURES - 1) { assertEquals(PairingGate.Result.WRONG, gate.check("000000")) }
        assertEquals(PairingGate.Result.LOCKED, gate.check("000000"))
        assertEquals(PairingGate.Result.LOCKED, gate.check("123456"))
    }

    @Test
    fun `pairing codes are six digits`() {
        repeat(200) { assertTrue(PairingGate.next().code.matches(Regex("[0-9]{6}"))) }
    }
}

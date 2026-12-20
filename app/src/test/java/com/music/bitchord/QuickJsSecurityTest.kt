package com.music.bitchord

import com.music.bitchord.data.sources.addon.AddonAuth
import com.music.bitchord.data.sources.module.QuickJsExecutor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import okhttp3.Dns
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import java.net.InetAddress

class QuickJsSecurityTest {

    @Test
    fun `blocks loopback and private IPv4 addresses from module access`() {
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("127.0.0.1"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("127.10.20.30"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("10.0.0.1"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("10.255.255.255"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("192.168.1.1"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("192.168.100.200"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("172.16.0.1"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("172.31.255.255"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("169.254.169.254"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("0.0.0.0"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("localhost"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("service.localhost"))
    }

    @Test
    fun `blocks loopback and link-local IPv6 addresses from module access`() {
        val loopbackV6 = InetAddress.getByName("::1")
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress(loopbackV6))

        val v4MappedV6 = InetAddress.getByName("::ffff:127.0.0.1")
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress(v4MappedV6))

        val v4MappedPrivate = InetAddress.getByName("::ffff:192.168.1.1")
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress(v4MappedPrivate))
    }

    @Test
    fun `allows public external IP addresses`() {
        assertFalse(QuickJsExecutor.isPrivateOrLocalAddress("8.8.8.8"))
        assertFalse(QuickJsExecutor.isPrivateOrLocalAddress("1.1.1.1"))
        assertFalse(QuickJsExecutor.isPrivateOrLocalAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(QuickJsExecutor.isPrivateOrLocalAddress(InetAddress.getByName("1.1.1.1")))
    }

    @Test
    fun `addon auth generates unrestricted local credentials without remote attestation`() = runBlocking {
        assertNull(AddonAuth.standingRefusal())
        AddonAuth.testHeaders = { host, rejected ->
            mapOf(
                AddonAuth.TOKEN_HEADER to "plonker-token-123",
                AddonAuth.PROOF_HEADER to "v1.123.proof",
                "X-Plonker-Token" to "plonker-token-123",
                "X-Plonker-Proof" to "v1.123.proof",
            )
        }
        val headers = AddonAuth.headersFor("addon.example.com")
        val token = headers[AddonAuth.TOKEN_HEADER]
        val proof = headers[AddonAuth.PROOF_HEADER]
        assertNotNull(token)
        assertNotNull(proof)
        assertTrue(token!!.startsWith("plonker-"))
        assertTrue(proof!!.startsWith("v1."))
        assertEquals(token, headers["X-Plonker-Token"])
        assertEquals(proof, headers["X-Plonker-Proof"])
        AddonAuth.testHeaders = null
    }

    @Test
    fun `blocks carrier-grade NAT, unique-local IPv6 and multicast addresses`() {
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("100.64.0.1"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress("100.127.255.254"))
        assertFalse(QuickJsExecutor.isPrivateOrLocalAddress("100.128.0.1"))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress(InetAddress.getByName("100.100.100.100")))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress(InetAddress.getByName("fd12:3456::1")))
        assertTrue(QuickJsExecutor.isPrivateOrLocalAddress(InetAddress.getByName("224.0.0.251")))
        assertFalse(QuickJsExecutor.isPrivateOrLocalAddress(InetAddress.getByName("2606:4700::1111")))
    }

    @Test
    fun `a redirect to a local address is refused before the request is sent`() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val lan = MockWebServer().apply { start(loopback, 0) }
        val api = MockWebServer().apply { start(loopback, 0) }
        try {
            api.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://127.0.0.1:${lan.port}/admin"))
            // "api.test" plays a public API. Both servers are on loopback, so only
            // the LAN stand-in's port counts as local here.
            val client = QuickJsExecutor.moduleHttpClient(
                dns = Dns { listOf(loopback) },
                blocked = { it.port == lan.port },
            )
            val error = runCatching {
                client.newCall(Request.Builder().url("http://api.test:${api.port}/search").build()).execute().close()
            }.exceptionOrNull()
            assertTrue("expected a refusal, got $error", generateSequence(error) { it.cause }.any { it is SecurityException })
            assertEquals(1, api.requestCount)
            assertEquals(0, lan.requestCount)
        } finally {
            api.shutdown()
            lan.shutdown()
        }
    }
}

package com.music.bitchord.data

import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The Proxy setting: which addresses it reads, which requests it takes, and
 * which open connections it retires. Nothing here connects anywhere or
 * installs the selector as the JVM's default.
 */
class NetworkProxyTest {

    @AfterTest fun turnItOff() {
        NetworkProxy.set("")
    }

    private fun address(type: NetworkProxy.Type, host: String, port: Int) = NetworkProxy.Address(type, host, port)

    /** What the selector answers when the setting doesn't apply: the JVM's own default, whatever it is here. */
    private fun systemAnswer(uri: URI): List<Proxy> =
        ProxySelector.getDefault()?.select(uri)?.takeIf { it.isNotEmpty() } ?: listOf(Proxy.NO_PROXY)

    @Test fun readsSocksAndHttpAddresses() {
        val socks = NetworkProxy.Type.SOCKS
        val http = NetworkProxy.Type.HTTP
        assertEquals(address(socks, "127.0.0.1", 1080), NetworkProxy.parse("socks5://127.0.0.1:1080"))
        assertEquals(address(socks, "proxy.example.com", 1080), NetworkProxy.parse("SOCKS5H://Proxy.Example.com:1080"))
        assertEquals(address(socks, "proxy.example.com", 9050), NetworkProxy.parse("socks://proxy.example.com:9050"))
        assertEquals(address(http, "proxy.example.com", 8080), NetworkProxy.parse("http://proxy.example.com:8080/"))
        // Without a scheme it is HTTP, as curl reads it.
        assertEquals(address(http, "10.0.0.2", 3128), NetworkProxy.parse("  10.0.0.2:3128  "))
        assertEquals(address(http, "my_proxy", 1), NetworkProxy.parse("my_proxy:1"))
        assertEquals(address(socks, "2001:db8::1", 65535), NetworkProxy.parse("socks5://[2001:DB8::1]:65535"))
        assertEquals(address(http, "::1", 8080), NetworkProxy.parse("[::1]:8080"))
    }

    @Test fun refusesWhatItCannotUse() {
        listOf(
            "", "   ",
            // A TLS proxy, and schemes it doesn't speak.
            "https://proxy.example.com:443", "ftp://proxy.example.com:21", "socks4://proxy.example.com:1080", "://proxy:1",
            // No port, or not one.
            "proxy.example.com", "proxy.example.com:", ":1080", "http://",
            "proxy.example.com:0", "proxy.example.com:65536", "proxy.example.com:123456",
            "proxy.example.com:80a", "proxy.example.com:-1",
            // A user name, a path, a query or a fragment.
            "user:secret@proxy.example.com:1080", "user@proxy.example.com:1080",
            "http://proxy.example.com:8080/path", "proxy.example.com:8080?x=1", "proxy.example.com:8080#top",
            "proxy .example.com:80",
            // IPv6 without brackets, or with something wrong inside them.
            "::1:1080", "[::1]", "[::1]1080", "[1.2.3.4]:80", "[fe80::1%25wlan0]:80", "[::g]:80", "[1::2::3]:80",
            // Not an address, or not a host name.
            "256.1.1.1:80", "1.2.3.04:80", "-proxy.example.com:80", ".example.com:80", "pro\u00e9xy.example.com:80",
        ).forEach { text ->
            assertNull(NetworkProxy.parse(text), "\"$text\"")
        }
    }

    @Test fun blankIsValidAndMeansOff() {
        assertTrue(NetworkProxy.isValid(""))
        assertTrue(NetworkProxy.isValid("  "))
        assertTrue(NetworkProxy.isValid("socks5://127.0.0.1:1080"))
        assertFalse(NetworkProxy.isValid("proxy.example.com"))
    }

    @Test fun anAddressReadsBackAsItWouldBeTyped() {
        assertEquals("socks5://127.0.0.1:1080", NetworkProxy.parse("socks5h://127.0.0.1:1080").toString())
        assertEquals("http://proxy.example.com:3128", NetworkProxy.parse("Proxy.Example.com:3128").toString())
        assertEquals("socks5://[2001:db8::1]:1080", NetworkProxy.parse("socks://[2001:db8::1]:1080").toString())
        listOf("socks5://127.0.0.1:1080", "http://proxy.example.com:3128", "socks5://[2001:db8::1]:1080").forEach {
            assertEquals(it, NetworkProxy.parse(it).toString())
        }
    }

    @Test fun theProxyIsGivenTheHostNameUnresolved() {
        val proxy = NetworkProxy.parse("socks5://proxy.example.com:1080")!!.proxy
        assertEquals(Proxy.Type.SOCKS, proxy.type())
        val target = proxy.address() as InetSocketAddress
        assertTrue(target.isUnresolved)
        assertEquals("proxy.example.com", target.hostString)
        assertEquals(1080, target.port)
        assertEquals(Proxy.Type.HTTP, NetworkProxy.parse("proxy.example.com:3128")!!.proxy.type())
    }

    @Test fun thisDeviceAndTheLocalNetworkAreLocal() {
        listOf(
            "", "localhost", "LOCALHOST.", "nas", "nas.local", "router.lan", "printer.home.arpa", "box.internal",
            "pc.localdomain", "app.localhost",
            "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.10", "169.254.10.20", "0.0.0.0",
            // Carrier-grade NAT, which Tailscale uses.
            "100.64.0.1", "100.127.255.254",
            "::1", "[::1]", "::", "fe80::1", "fe80::1%wlan0", "fd12:3456::1", "fc00::1", "::ffff:192.168.1.1",
        ).forEach { assertTrue(NetworkProxy.isLocal(it), it) }
    }

    @Test fun everywhereElseIsNot() {
        listOf(
            "music.youtube.com", "example.local.com", "lan.example.com",
            "8.8.8.8", "1.1.1.1", "100.63.255.255", "100.128.0.1", "172.32.0.1", "192.169.0.1",
            "2001:4860:4860::8888", "[2606:4700::1111]", "fe00::1", "::ffff:8.8.8.8",
        ).forEach { assertFalse(NetworkProxy.isLocal(it), it) }
    }

    @Test fun onlyWebRequestsBeyondTheLocalNetworkTakeIt() {
        assertTrue(NetworkProxy.applies("https", "music.youtube.com"))
        assertTrue(NetworkProxy.applies("HTTP", "example.com"))
        assertTrue(NetworkProxy.applies("ws", "example.com"))
        assertTrue(NetworkProxy.applies("wss", "example.com"))
        assertFalse(NetworkProxy.applies("https", "192.168.1.10"))
        assertFalse(NetworkProxy.applies("http", "localhost"))
        assertFalse(NetworkProxy.applies("ftp", "example.com"))
        assertFalse(NetworkProxy.applies("socket", "example.com"))
        assertFalse(NetworkProxy.applies(null, "example.com"))
        assertFalse(NetworkProxy.applies("https", null))
    }

    @Test fun readsAddressesWithoutLookingThemUp() {
        assertEquals("1.2.3.4", NetworkProxy.ipAddress("1.2.3.4")?.hostAddress)
        assertEquals("255.255.255.255", NetworkProxy.ipAddress("255.255.255.255")?.hostAddress)
        assertEquals("2001:db8:0:0:0:0:0:1", NetworkProxy.ipAddress("2001:db8::1")?.hostAddress)
        assertEquals("abcd:0:0:0:0:0:0:ef", NetworkProxy.ipAddress("ABCD::EF")?.hostAddress)
        assertEquals("0:0:0:0:0:0:0:0", NetworkProxy.ipAddress("::")?.hostAddress)
        assertEquals("1:0:0:0:0:0:0:0", NetworkProxy.ipAddress("1::")?.hostAddress)
        assertEquals("1:2:3:4:5:6:7:8", NetworkProxy.ipAddress("1:2:3:4:5:6:7:8")?.hostAddress)
        assertEquals("64:ff9b:0:0:0:0:102:304", NetworkProxy.ipAddress("64:ff9b::1.2.3.4")?.hostAddress)
        assertEquals("1:2:3:4:5:6:102:304", NetworkProxy.ipAddress("1:2:3:4:5:6:1.2.3.4")?.hostAddress)
        // An IPv4-mapped address is the IPv4 one.
        assertEquals("192.168.1.1", NetworkProxy.ipAddress("::ffff:192.168.1.1")?.hostAddress)
        listOf(
            "example.com", "1.2.3", "1.2.3.4.5", "256.0.0.1", "01.2.3.4", "1.2.3.4 ",
            "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1::2::3", "1:::2", ":1:2:3:4:5:6:7", "1:2:3:4:5:6:7:",
            "12345::", "::g", "1.2.3.4::", "::1.2.3.4:5", "1:2:3:4:5:6:7:1.2.3.4", "1::2:3:4:5:6:7:8", "fe80::1%wlan0",
        ).forEach { assertNull(NetworkProxy.ipAddress(it), it) }
    }

    @Test fun theSelectorSendsWebRequestsToTheProxyOnlyWhileItIsSet() {
        val web = URI("https://music.youtube.com/youtubei/v1/browse")
        val socket = URI("wss://example.com/socket")
        val nas = URI("http://192.168.1.10:8080/remote.php/dav")
        assertEquals(systemAnswer(web), NetworkProxy.selector.select(web))

        NetworkProxy.set("socks5://127.0.0.1:1080")
        val ours = NetworkProxy.current!!.proxy
        assertEquals(listOf(ours), NetworkProxy.selector.select(web))
        assertEquals(listOf(ours), NetworkProxy.selector.select(socket))
        // The local network goes the way it went before.
        assertEquals(systemAnswer(nas), NetworkProxy.selector.select(nas))

        NetworkProxy.set("")
        assertNull(NetworkProxy.current)
        assertEquals(systemAnswer(web), NetworkProxy.selector.select(web))
    }

    @Test fun theSameAddressTypedAgainChangesNothingAndNonsenseTurnsItOff() {
        NetworkProxy.set("socks5://127.0.0.1:1080")
        val before = NetworkProxy.current
        NetworkProxy.set("  SOCKS5://127.0.0.1:1080 ")
        assertSame(before, NetworkProxy.current)

        NetworkProxy.set("not a proxy")
        assertNull(NetworkProxy.current)
    }

    @Test fun aConnectionOpenedUnderAnEarlierSettingIsRetired() {
        val host = "music.youtube.com"
        NetworkProxy.set("socks5://127.0.0.1:1080")
        val first = NetworkProxy.current!!.proxy
        // Direct, where the proxy now applies.
        assertTrue(NetworkProxy.isStale(Proxy.NO_PROXY, "https", host))
        assertFalse(NetworkProxy.isStale(first, "https", host))
        // The local network never went through it.
        assertFalse(NetworkProxy.isStale(Proxy.NO_PROXY, "http", "192.168.1.10"))

        NetworkProxy.set("http://10.0.0.2:3128")
        val second = NetworkProxy.current!!.proxy
        assertTrue(NetworkProxy.isStale(first, "https", host))
        assertFalse(NetworkProxy.isStale(second, "https", host))
        // A replaced proxy is done with, even where the new one doesn't apply.
        assertTrue(NetworkProxy.isStale(first, "http", "192.168.1.10"))

        NetworkProxy.set("")
        assertTrue(NetworkProxy.isStale(first, "https", host))
        assertTrue(NetworkProxy.isStale(second, "https", host))
        assertFalse(NetworkProxy.isStale(Proxy.NO_PROXY, "https", host))

        // Set again, the first one is in use once more.
        NetworkProxy.set("socks5://127.0.0.1:1080")
        assertFalse(NetworkProxy.isStale(first, "https", host))
        assertTrue(NetworkProxy.isStale(second, "https", host))
    }
}

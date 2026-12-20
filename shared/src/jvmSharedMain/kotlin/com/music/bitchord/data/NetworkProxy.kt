package com.music.bitchord.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.Request
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The app's own proxy, Settings → Miscellaneous → Proxy: an HTTP or SOCKS5
 * proxy that the app's web requests go through, whatever the system's
 * network settings say.
 *
 * It works as a [ProxySelector], [selector], which [install] also makes the
 * JVM's default. OkHttp reads the default once, when a client is built, so
 * installing it from Application.attachBaseContext, before anything has built
 * one, reaches every client in the app, the ones Ktor builds for itself
 * included. [Http]'s clients name it outright as well, since Android swaps
 * the default back to its own when the system proxy changes. After that,
 * changing the setting needs no client rebuilt: the selector reads [current]
 * for every new connection.
 *
 * Off, every question goes to the selector it replaced, so a proxy set on the
 * Wi-Fi network keeps working as it did. On, web requests go to the proxy and
 * nowhere else. If it can't be reached they fail rather than quietly going
 * out directly. Addresses on this device or the local network are the
 * exception and keep going the old way, since a proxy somewhere else can't
 * reach a NAS on the home Wi-Fi.
 *
 * SOCKS gets the host name unresolved, so the proxy looks it up and nothing
 * is asked of the local DNS. Not covered: the WebView sign-in pages, and
 * what Android does on the app's behalf, such as Cast.
 */
object NetworkProxy {
    enum class Type { HTTP, SOCKS }

    /** A proxy as [parse] reads it. [host] is lower case, without brackets for IPv6. */
    data class Address(val type: Type, val host: String, val port: Int) {
        val proxy: Proxy = Proxy(
            if (type == Type.HTTP) Proxy.Type.HTTP else Proxy.Type.SOCKS,
            InetSocketAddress.createUnresolved(host, port),
        )

        override fun toString(): String {
            val scheme = if (type == Type.HTTP) "http" else "socks5"
            val shown = if (':' in host) "[$host]" else host
            return "$scheme://$shown:$port"
        }
    }

    /** The proxy in force, or null for none. */
    @Volatile
    var current: Address? = null
        private set

    /** Proxies set before [current], whose open connections are not to be used again. */
    @Volatile
    private var retired: Set<Proxy> = emptySet()

    /** The default selector from before [install]; asked whenever the proxy doesn't apply. */
    @Volatile
    private var fallback: ProxySelector? = null

    /** Where requests look for this proxy, installed or not. See [NetworkProxy]. */
    val selector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            requireNotNull(uri) { "uri" }
            val ours = current
            if (ours != null && applies(uri.scheme, uri.host)) return listOf(ours.proxy)
            return systemSelector()?.select(uri)?.takeIf { it.isNotEmpty() } ?: listOf(Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) {
            // Ours has nothing to learn from a failure: there is no other
            // route to try instead of it.
            if (address != null && address == current?.proxy?.address()) return
            systemSelector()?.connectFailed(uri, address, error)
        }
    }

    /** The system's own answer: today's default, unless that is [selector] itself. */
    private fun systemSelector(): ProxySelector? {
        val default = ProxySelector.getDefault()
        return if (default == null || default === selector) fallback else default
    }

    /**
     * Makes [selector] the JVM default and applies the setting as saved, which
     * the caller reads straight from storage: this runs before anything else
     * in the app, AppSettings included. Safe to call again.
     */
    @Synchronized
    fun install(saved: String?) {
        current = saved?.let(::parse)
        val default = ProxySelector.getDefault()
        if (default !== selector) {
            fallback = default
            ProxySelector.setDefault(selector)
        }
    }

    /**
     * Applies [text], as [parse] reads it: blank, or anything it can't read,
     * turns the proxy off. New connections follow at once. Idle ones are closed,
     * and one in use is closed once its request is done, see
     * [retireStaleConnections], so a stream already playing moves over at its
     * next request instead of going on as it was.
     */
    @Synchronized
    fun set(text: String) {
        val next = parse(text)
        val previous = current
        if (next == previous) return
        current = next
        var stale = retired
        if (previous != null) stale = stale + previous.proxy
        if (next != null) stale = stale - next.proxy
        retired = stale
        // Off the caller's thread: closing a TLS socket writes to the network.
        thread(name = "proxy-switch", isDaemon = true) {
            runCatching { Http.baseClient.connectionPool.evictAll() }
        }
    }

    /**
     * Whether a connection made through [routeProxy] is one the setting no
     * longer allows for [scheme]://[host]: direct, or through another proxy,
     * where the setting now asks for its own; or through a proxy since turned
     * off or replaced.
     */
    internal fun isStale(routeProxy: Proxy, scheme: String, host: String): Boolean {
        val ours = current
        return if (ours != null && applies(scheme, host)) routeProxy != ours.proxy else routeProxy in retired
    }

    /**
     * Adds `Connection: close` to a request going out on a connection that
     * [isStale] — an HTTP/2 one included, which OkHttp then stops handing
     * new requests to — so a connection opened under the old setting is used
     * for this one request and no more. Without it a busy connection, such as
     * the one a playing song streams over, would go on being reused for as
     * long as requests kept coming. A network interceptor, the only kind that
     * sees the connection.
     */
    val retireStaleConnections: Interceptor = Interceptor { chain ->
        val request = chain.request()
        val routeProxy = chain.connection()?.route()?.proxy
        if (routeProxy != null && isStale(routeProxy, request.url.scheme, request.url.host)) {
            chain.proceed(request.newBuilder().header("Connection", "close").build())
        } else {
            chain.proceed(request)
        }
    }

    /**
     * Reads a proxy address: `socks5://host:port`, `http://host:port`, or a
     * bare `host:port`, which is HTTP as curl reads it. `socks` and `socks5h`
     * mean SOCKS5 too. IPv6 goes in brackets. The port is required: a proxy
     * has no standard one to guess. Null for blank text and for anything else,
     * a user name or path included, since neither is supported; nor is
     * `https://`, a TLS connection to the proxy itself.
     */
    fun parse(text: String): Address? {
        var rest = text.trim()
        if (rest.isEmpty()) return null
        val schemeEnd = rest.indexOf("://")
        val type = if (schemeEnd < 0) {
            Type.HTTP
        } else {
            val scheme = rest.substring(0, schemeEnd).lowercase(Locale.ROOT)
            rest = rest.substring(schemeEnd + 3)
            when (scheme) {
                "http" -> Type.HTTP
                "socks", "socks5", "socks5h" -> Type.SOCKS
                else -> return null
            }
        }
        rest = rest.removeSuffix("/")
        if (rest.any { it == '@' || it == '/' || it == '?' || it == '#' || it.isWhitespace() }) return null
        val host: String
        val portText: String
        if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            if (close < 0 || rest.getOrNull(close + 1) != ':') return null
            host = rest.substring(1, close)
            portText = rest.substring(close + 2)
            if (':' !in host || '%' in host || ipAddress(host) == null) return null
        } else {
            val colon = rest.lastIndexOf(':')
            if (colon <= 0 || rest.indexOf(':') != colon) return null
            host = rest.substring(0, colon)
            portText = rest.substring(colon + 1)
            if (!isHostName(host)) return null
            if (IPV4.matches(host) && ipAddress(host) == null) return null
        }
        if (portText.isEmpty() || portText.length > 5 || !portText.all { it in '0'..'9' }) return null
        val port = portText.toInt()
        if (port !in 1..65535) return null
        return Address(type, host.lowercase(Locale.ROOT), port)
    }

    /** Blank (no proxy) or an address [parse] can read. */
    fun isValid(text: String): Boolean = text.isBlank() || parse(text) != null

    /**
     * Asks YouTube for its empty test page through the proxy in [text], or
     * directly when it is blank, and reports whether that worked. Nothing is
     * saved: the editor's Test button.
     */
    suspend fun test(text: String): Result<Unit> = withContext(Dispatchers.IO) {
        val address = parse(text)
        if (address == null && text.isNotBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Not a proxy address"))
        }
        val client = Http.baseClient.newBuilder()
            .proxy(address?.proxy ?: Proxy.NO_PROXY)
            // Its own pool, kept empty: a test connection is not one to keep.
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .connectTimeout(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
        try {
            client.newCall(Request.Builder().url(TEST_URL).build()).execute().use { response ->
                if (response.isSuccessful) {
                    Result.success(Unit)
                } else {
                    // An HTTP proxy that refuses a request answers it itself.
                    Result.failure(IOException("HTTP ${response.code}"))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(IOException(error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName, error))
        }
    }

    /**
     * Whether the proxy applies to a request for [scheme]://[host]: web
     * requests, unless [host] is this device or on the local network.
     * Decided from the name alone; looking it up would be asking the very DNS
     * a SOCKS proxy is there to stand in for.
     */
    internal fun applies(scheme: String?, host: String?): Boolean {
        if (scheme == null || host == null) return false
        if (scheme.lowercase(Locale.ROOT) !in WEB_SCHEMES) return false
        return !isLocal(host)
    }

    /** This device, or the local network, by its name or address. */
    internal fun isLocal(rawHost: String): Boolean {
        val host = rawHost.removePrefix("[").removeSuffix("]").removeSuffix(".").lowercase(Locale.ROOT)
        if (host.isEmpty()) return true
        if (':' in host || IPV4.matches(host)) {
            val address = ipAddress(host.substringBefore('%')) ?: return false
            return isLocalAddress(address)
        }
        if (host == "localhost" || '.' !in host) return true
        return LOCAL_SUFFIXES.any { host.endsWith(it) }
    }

    private fun isLocalAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) {
            return true
        }
        val bytes = address.address
        return when (address) {
            // 100.64.0.0/10, carrier-grade NAT, which Tailscale uses too.
            is Inet4Address -> bytes[0].toInt() == 100 && (bytes[1].toInt() and 0xC0) == 64
            // fc00::/7, unique local addresses.
            is Inet6Address -> (bytes[0].toInt() and 0xFE) == 0xFC
            else -> false
        }
    }

    /**
     * [literal] as an IPv4 or IPv6 address, or null when it isn't one. Parsed
     * here, never by [InetAddress.getByName]: on Android that looks up
     * anything it can't parse as a host name, which is the DNS query this
     * class exists to keep from happening. An IPv4-mapped IPv6 address comes
     * back as the IPv4 one.
     */
    internal fun ipAddress(literal: String): InetAddress? {
        val bytes = if (':' in literal) ipv6Bytes(literal) else ipv4Bytes(literal)
        return bytes?.let { runCatching { InetAddress.getByAddress(it) }.getOrNull() }
    }

    private fun ipv4Bytes(text: String): ByteArray? {
        if (!IPV4.matches(text)) return null
        val parts = text.split('.')
        if (parts.any { it.length > 1 && it.startsWith('0') }) return null
        val values = parts.map { it.toInt() }
        if (values.any { it > 255 }) return null
        return ByteArray(4) { values[it].toByte() }
    }

    private fun ipv6Bytes(text: String): ByteArray? {
        val halves = text.split("::")
        if (halves.size > 2) return null
        val compressed = halves.size == 2
        // An IPv4 tail can only end the address: after "::" when there is one.
        val head = ipv6Words(halves[0], allowIpv4 = !compressed) ?: return null
        val tail = if (compressed) ipv6Words(halves[1], allowIpv4 = true) ?: return null else emptyList()
        val missing = 8 - head.size - tail.size
        if (if (compressed) missing < 1 else missing != 0) return null
        val full = head + List(if (compressed) missing else 0) { 0 } + tail
        return ByteArray(16) { i -> (full[i / 2] shr (if (i % 2 == 0) 8 else 0)).toByte() }
    }

    /** The 16-bit groups of one side of an IPv6 address's "::", or null if any is malformed. */
    private fun ipv6Words(part: String, allowIpv4: Boolean): List<Int>? {
        if (part.isEmpty()) return emptyList()
        val groups = part.split(':')
        val words = ArrayList<Int>(8)
        for ((index, group) in groups.withIndex()) {
            if ('.' in group) {
                if (!allowIpv4 || index != groups.lastIndex) return null
                val v4 = ipv4Bytes(group) ?: return null
                words += ((v4[0].toInt() and 0xFF) shl 8) or (v4[1].toInt() and 0xFF)
                words += ((v4[2].toInt() and 0xFF) shl 8) or (v4[3].toInt() and 0xFF)
            } else {
                if (group.isEmpty() || group.length > 4) return null
                if (!group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                words += group.toInt(16)
            }
        }
        return words
    }

    private fun isHostName(host: String): Boolean =
        host.isNotEmpty() && host.length <= 253 && !host.startsWith('.') && !host.startsWith('-') &&
            host.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '.' || it == '_' }

    private val WEB_SCHEMES = setOf("http", "https", "ws", "wss")
    private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home.arpa", ".internal", ".localdomain", ".localhost")
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private const val TEST_URL = "https://www.youtube.com/generate_204"
    private const val TEST_TIMEOUT_SECONDS = 15L
}

package com.music.bitchord.data

import android.security.NetworkSecurityPolicy
import java.net.URI

/**
 * Plain `http://` checks, asked before an address is saved.
 *
 * The network security config allows cleartext to every host, because home
 * servers are reached by address and Android can't limit cleartext to private
 * ranges. So [blocked] is false for every address in current builds. It stays
 * for a build or device policy that turns cleartext off again, where every
 * request would die inside the platform with an error that names no cause.
 *
 * [exposed] is the check that matters now: `http://` to a host that isn't on
 * the local network, where a password and everything else cross the internet
 * readable.
 */
object Cleartext {
    fun blocked(url: String): Boolean {
        if (!url.trim().startsWith("http://", ignoreCase = true)) return false
        return runCatching {
            val host = URI(url.trim()).host ?: return false
            !NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)
        }.getOrDefault(false)
    }

    const val MESSAGE = "This build only connects over https://. Use an https:// address."

    /**
     * Whether [url] is plain `http://` to a host off the local network. Local
     * means localhost, a bare name like `nas`, a name under a suffix only home
     * routers answer, or a loopback, private, link-local, carrier-grade NAT
     * (Tailscale) or unique-local address. Parsed by hand, never resolved, so
     * it is safe to call while composing.
     */
    fun exposed(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true)) return false
        val authority = trimmed.substring("http://".length)
            .substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substring(1).substringBefore(']').substringBefore('%')
        } else {
            authority.substringBefore(':')
        }.lowercase().trimEnd('.')
        return host.isNotEmpty() && !isLocalHost(host)
    }

    private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".localhost")

    private fun isLocalHost(host: String): Boolean {
        if (host == "localhost" || LOCAL_SUFFIXES.any { host.endsWith(it) }) return true
        if (':' in host) return isLocalV6(host)
        ipv4(host)?.let { return isPrivateV4(it[0], it[1]) }
        // A bare name is answered by the router's DNS, so it is on the LAN.
        return '.' !in host
    }

    private fun ipv4(host: String): List<Int>? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = parts.map { part ->
            if (part.length !in 1..3 || !part.all(Char::isDigit)) return null
            part.toInt()
        }
        return octets.takeIf { it.all { octet -> octet <= 255 } }
    }

    private fun isPrivateV4(a: Int, b: Int): Boolean =
        a == 0 || a == 10 || a == 127 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168)

    private fun isLocalV6(host: String): Boolean {
        if (host == "::1" || host == "::") return true
        ipv4(host.substringAfter("::ffff:", missingDelimiterValue = ""))?.let { return isPrivateV4(it[0], it[1]) }
        // fc00::/7 unique-local and fe80::/10 link-local, written out in full.
        val first = host.substringBefore(':')
        return first.length == 4 &&
            (first.startsWith("fc") || first.startsWith("fd") || first.substring(0, 3) in setOf("fe8", "fe9", "fea", "feb"))
    }
}

package com.aethershield.sharing

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * The share proxy is a door into the phone's own tunnel. Without this policy a guest could
 * ask it to CONNECT to `127.0.0.1:<port>` or `192.168.x.x` and reach services that are only
 * bound to the phone or its LAN, i.e. a local SSRF. Public destinations only.
 *
 * Ordinary host names are deliberately NOT resolved with the phone's DNS here. That lookup
 * was both a latency trap and a censorship trap on restricted networks: poisoned answers
 * (private "blocked" IPs) turned every HTTP CONNECT into a 403, while the equivalent SOCKS5
 * request worked because the tunnel resolves names at its exit. Domain names are forwarded
 * to the core, which resolves them inside the tunnel. IP literals are checked exactly, and
 * obviously local names are rejected syntactically.
 */
internal object DestinationPolicy {

    fun isAllowed(host: String, port: Int): Boolean {
        if (port !in 1..65535) return false
        val name = host.trim().removeSurrounding("[", "]").trimEnd('.')
        if (name.isBlank()) return false
        val lower = name.lowercase()
        if (lower == "localhost" || LOCAL_SUFFIXES.any { lower.endsWith(it) }) {
            return false
        }

        literalAddress(name)?.let { return !isBlocked(it) }

        // Single-label names are LAN/NetBIOS names; public destinations use a dotted name.
        return '.' in name
    }

    fun isBlocked(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isMulticastAddress
        ) return true

        if (address is Inet4Address) {
            val bytes = address.address
            val first = bytes[0].toInt() and 0xff
            val second = bytes[1].toInt() and 0xff
            if (first == 0) return true
            if (address.isSiteLocalAddress) return true
            // 100.64.0.0/10 carrier-grade NAT
            if (first == 100 && second in 64..127) return true
            // 198.18.0.0/15 benchmarking, 192.0.0.0/24 protocol assignments
            if (first == 198 && second in 18..19) return true
            if (first == 192 && second == 0) return true
            // 240.0.0.0/4 reserved (includes broadcast)
            if (first >= 240) return true
        }

        if (address is Inet6Address) {
            val first = address.address[0].toInt() and 0xff
            // fc00::/7 unique-local
            if ((first and 0xfe) == 0xfc) return true
            // fe80::/10 link-local is already covered by isLinkLocalAddress
            // ff00::/8 multicast is covered by isMulticastAddress
        }

        return address in localAddresses
    }

    /** Only used for literals, so a hostname never triggers a blocking DNS lookup here. */
    private fun literalAddress(host: String): InetAddress? {
        val looksV4 = host.all { it.isDigit() || it == '.' } && '.' in host
        val looksV6 = ':' in host
        if (!looksV4 && !looksV6) return null
        return runCatching { InetAddress.getByName(host) }.getOrNull()
    }

    /** Names that can only point at the LAN/this device; no public site needs these. */
    private val LOCAL_SUFFIXES = listOf(
        ".local",
        ".localhost",
        ".lan",
        ".home",
        ".home.arpa",
        ".internal",
        ".intranet",
        ".corp",
        ".localdomain",
    )

    /** Addresses assigned to this phone: they are not reachable from the LAN, but are local. */
    private val localAddresses: Set<InetAddress> by lazy {
        runCatching {
            NetworkInterface.getNetworkInterfaces()
                ?.toList()
                ?.flatMap { it.inetAddresses.toList() }
                ?.toSet()
                .orEmpty()
        }.getOrDefault(emptySet())
    }
}

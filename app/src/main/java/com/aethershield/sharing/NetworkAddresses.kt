package com.aethershield.sharing

import java.net.Inet4Address
import java.net.NetworkInterface

/** A local IPv4 address the phone can be reached on from the LAN. */
data class LocalAddress(val interfaceName: String, val ip: String)

object NetworkAddresses {

    /**
     * Every non-loopback, site-local IPv4 on a Wi-Fi/hotspot/Ethernet interface, so both a
     * home Wi-Fi and a hotspot (a second interface) show up. Cellular (`rmnet*`, `ccmni*`)
     * and VPN (`tun*`) interfaces are excluded: advertising a cellular address to a guest on
     * the Wi-Fi would just give it an address it cannot reach.
     */
    fun ipv4(): List<LocalAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces()
            .toList()
            .filter { it.isUp && !it.isLoopback && isShareableInterface(it.name) }
            .flatMap { nif ->
                nif.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && it.isSiteLocalAddress }
                    .map { LocalAddress(nif.name, it.hostAddress.orEmpty()) }
            }
            .distinctBy { it.ip }
            .sortedBy { priority(it.interfaceName) }
    }.getOrDefault(emptyList())

    fun primary(): LocalAddress? = ipv4().firstOrNull()

    /**
     * Interface names are the only portable signal Android gives us here. This allowlist
     * covers Wi-Fi (`wlan*`), hotspots (`ap*`, `swlan*`, `softap*`) and Ethernet
     * (`eth*`, `en*` on some Chromebooks); everything else (cellular, VPN, p2p) is ignored.
     */
    internal fun isShareableInterface(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith("wlan") ||
            lower.startsWith("ap") ||
            lower.startsWith("swlan") ||
            lower.startsWith("softap") ||
            lower.startsWith("eth") ||
            lower.startsWith("en")
    }

    private fun priority(name: String): Int {
        val lower = name.lowercase()
        return when {
            lower.startsWith("wlan") -> 0
            lower.startsWith("ap") || lower.startsWith("softap") || lower.startsWith("swlan") -> 1
            else -> 2
        }
    }
}

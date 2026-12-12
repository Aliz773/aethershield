package com.aethershield.vpn

/**
 * Keeps the stored per-app bypass list safe to hand to [android.net.VpnService.Builder].
 *
 * The app itself is always excluded from the tunnel (otherwise its core sockets would loop
 * back into the VPN), so a stale selection that contains our own package must be ignored.
 * Ordering is deterministic and duplicates are dropped; the builder does not need them.
 */
internal object BypassPolicy {

    fun packages(selected: Collection<String>, selfPackage: String): List<String> =
        selected.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != selfPackage }
            .distinct()
            .sorted()
            .toList()
}

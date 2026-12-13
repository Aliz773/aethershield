package com.aethershield.core

/**
 * The exact argv handed to the Aether CLI.
 *
 * Kept pure and out of the engine so the flags can be asserted in a JVM test instead of
 * being discovered on a phone. Every flag here comes from the embedded `--help` of the
 * shipped v2.5.0 binary; none of them makes the core ask a question on stdin.
 */
object AetherArgs {

    const val LOOPBACK = "127.0.0.1"

    /**
     * @param port the main SOCKS5 listener, always the WARP exit.
     * @param layerPort the second listener that `--tor` / `--psiphon` opens; unused when the
     *   mode carries no layer.
     * @param psiphonBinary where `psiphon-tunnel-core` was found, when the mode needs it.
     * @param nativeLibDir Android's extracted native library directory. Aether 2.5.0 looks
     *   there for `liblyrebird.so` (the Tor pluggable transport) before trying writable paths.
     */
    fun build(
        settings: VpnSettings,
        port: Int,
        layerPort: Int = 0,
        psiphonBinary: String? = null,
        nativeLibDir: String? = null,
    ): List<String> = buildList {
        val mode = settings.mode
        require(mode != TunnelMode.SMART) { "Smart must be resolved to a concrete mode first" }

        addAll(mode.cliFlags)
        // Never rely on the 1819 default: a leftover core from a previous run would own it.
        addAll(listOf("--bind", "$LOOPBACK:$port"))
        // The layered exit lives on its own port, so it is named rather than guessed (1820/1821).
        mode.layer.bindFlag?.let { addAll(listOf(it, "$LOOPBACK:$layerPort")) }

        // tor-only runs no WARP tunnel, so every gateway flag below is meaningless there --
        // and naming one it does not understand is a risk worth not taking.
        if (mode.isTunnel) {
            if (mode.usesMasque) {
                add(if (settings.transport == Transport.HTTP2_TCP) "--h2" else "--h3")
                // `--masque-sni` is accepted by both carriers; an invalid list never reaches
                // the core because VpnSettings.validate() stops the connect first.
                if (MasqueSni.problem(settings.masqueSni) == null) {
                    MasqueSni.normalize(settings.masqueSni)
                        ?.let { addAll(listOf("--masque-sni", it)) }
                }
                // The hand-off is an HTTP/3 trick and the core refuses it with --h2 or -6.
                if (settings.canUseForeignHandshake) {
                    settings.handshakeVia
                        ?.takeIf { PsiphonCountries.supports(it) }
                        ?.let { addAll(listOf("--handshake-via", it.uppercase())) }
                }
            }
            add(settings.scan.cliFlag)
            add(settings.ip.flag)
            settings.noize.cliValue?.let { addAll(listOf("--noize", it)) }
            add("--quick-reconnect")

            // Only gool dials its WireGuard hop through a public NAT64; a selected country is
            // what puts the exit there. With AUTO and a foreign handshake the core dials
            // directly; naming a country still wins, as it does on the core's own CLI.
            if (mode.isGool) {
                settings.nat64.cliValue?.let { addAll(listOf("--nat64", it)) }
            }
        }

        // A foreign handshake starts Psiphon internally even when the selected mode is not a
        // Psiphon layer, so the binary has to be named in both cases.
        if ((mode.needsPsiphonBinary || settings.foreignHandshakeActive) && psiphonBinary != null) {
            addAll(listOf("--psiphon-bin", psiphonBinary))
        }
        nativeLibDir?.let { addAll(listOf("--native-lib-dir", it)) }
        // Only Psiphon has selectable egress regions; a WARP exit is whatever edge the scan
        // landed on, and `--exit-loc` (a reject filter, not a picker) proved useless in practice.
        if (mode.hasSelectableCountry) {
            settings.psiphonRegion?.takeIf { PsiphonCountries.supports(it) }?.let {
                addAll(listOf("--psiphon-region", it.uppercase()))
            }
        }
        // tor-only never enrols a WARP identity, and naming a team there would only make the
        // core explain why. The team is kept in settings for when a tunnel mode comes back.
        if (mode.isTunnel) {
            settings.zeroTrust.normalizedTeam?.let { team ->
                addAll(listOf("--team", team))
                if (settings.zeroTrust.gateway) add("--gateway")
            }
        }
        addAll(listOf("--log-level", "info"))
    }

    /**
     * Secrets are handed over in the child's environment, not argv: `/proc/<pid>/cmdline` is
     * far more widely readable than `environ`, and a process list must never show a token.
     */
    fun environment(settings: VpnSettings): Map<String, String> {
        val trust = settings.zeroTrust
        if (!trust.enabled || !settings.mode.isTunnel) return emptyMap()
        return buildMap {
            when (trust.auth) {
                ZeroTrustAuth.SERVICE_TOKEN -> {
                    trust.clientId?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { put("AETHER_ACCESS_CLIENT_ID", it) }
                    trust.clientSecret?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { put("AETHER_ACCESS_CLIENT_SECRET", it) }
                }
                ZeroTrustAuth.ACCESS_TOKEN ->
                    trust.accessToken?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { put("AETHER_ACCESS_TOKEN", it) }
                ZeroTrustAuth.NONE -> Unit
            }
        }
    }
}

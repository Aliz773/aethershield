package com.aethershield.core

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Preparing : ConnectionState
    data object Connecting : ConnectionState
    /**
     * [sinceElapsedRealtime] is a `SystemClock.elapsedRealtime()` value, not a wall clock:
     * it is immune to the user or NTP changing the device time, and it is the base an
     * Android `Chronometer` expects.
     */
    data class Connected(val sinceElapsedRealtime: Long) : ConnectionState
    data object Reconnecting : ConnectionState
    data object Disconnecting : ConnectionState
    data class Error(val message: String) : ConnectionState
}

val ConnectionState.isIdle: Boolean
    get() = this is ConnectionState.Disconnected || this is ConnectionState.Error

/**
 * An extra hop carried by the WARP tunnel (`--tor` / `--psiphon`).
 *
 * The core does not move the exit when one of these is on: it keeps the WARP exit on `--bind`
 * and opens a *second* SOCKS listener on [bindFlag] that comes out of tor/psiphon. Routing the
 * device through that layer therefore means pointing the TUN at that second port, which is what
 * the engine does.
 */
enum class Layer(val flag: String?, val bindFlag: String?) {
    NONE(null, null),
    TOR("--tor", "--tor-bind"),
    PSIPHON("--psiphon", "--psiphon-bind"),
}

/**
 * Every mode the shipped v2.5.0 binary can actually run, named the way the other Aether GUIs
 * name them: a protocol (MASQUE / WireGuard / gool / MIM) optionally carrying tor or psiphon.
 *
 * [SMART] is not a flag set: it walks [SmartPlan.order] until something connects.
 * All the other flags are taken from the binary's own `--help`.
 */
enum class TunnelMode(
    val cliFlags: List<String>,
    val usesMasque: Boolean,
    val layer: Layer = Layer.NONE,
    /** False for smart and tor-only: there is no WARP tunnel to scan for. */
    val isTunnel: Boolean = true,
) {
    SMART(emptyList(), usesMasque = false, isTunnel = false),
    MASQUE(listOf("--masque"), usesMasque = true),
    WIREGUARD(listOf("--wg"), usesMasque = false),
    GOOL(listOf("--gool"), usesMasque = true),
    MIM(listOf("--mim"), usesMasque = true),
    WIREGUARD_PSIPHON(listOf("--wg", "--psiphon"), usesMasque = false, layer = Layer.PSIPHON),
    GOOL_PSIPHON(listOf("--gool", "--psiphon"), usesMasque = true, layer = Layer.PSIPHON),
    MASQUE_PSIPHON(listOf("--masque", "--psiphon"), usesMasque = true, layer = Layer.PSIPHON),
    WIREGUARD_TOR(listOf("--wg", "--tor"), usesMasque = false, layer = Layer.TOR),
    GOOL_TOR(listOf("--gool", "--tor"), usesMasque = true, layer = Layer.TOR),
    MASQUE_TOR(listOf("--masque", "--tor"), usesMasque = true, layer = Layer.TOR),
    GOOL_CLASSIC(listOf("--gool-classic"), usesMasque = false),
    TOR_ONLY(listOf("--tor-only"), usesMasque = false, isTunnel = false),
}

/** Tor needs minutes to bootstrap, whether it is the whole tunnel or a layer inside one. */
val TunnelMode.slowStart: Boolean
    get() = this == TunnelMode.TOR_ONLY || layer == Layer.TOR

/**
 * Whether the HTTP/2-vs-HTTP/3 choice is meaningful. Smart is included because it may land on
 * MASQUE, and disabling the chips for it would take the choice away for no reason.
 */
val TunnelMode.mayUseMasque: Boolean
    get() = usesMasque || this == TunnelMode.SMART

/** Psiphon modes execute the bundled `libpsiphon-tunnel-core.so`; the engine fails fast if it is absent. */
val TunnelMode.needsPsiphonBinary: Boolean
    get() = layer == Layer.PSIPHON

/**
 * Only a Psiphon exit has selectable countries: `--psiphon-region` asks Psiphon for an egress
 * region, while a plain WARP exit is whatever edge the scan lands on -- there is nothing to ask.
 */
val TunnelMode.hasSelectableCountry: Boolean
    get() = layer == Layer.PSIPHON

/** Modes whose outer hop is gool, the only ones where `--nat64` changes the exit country. */
val TunnelMode.isGool: Boolean
    get() = this == TunnelMode.GOOL ||
        this == TunnelMode.GOOL_PSIPHON ||
        this == TunnelMode.GOOL_TOR

/**
 * The country gool's inner WireGuard hop is dialled from (`--nat64`). Cloudflare puts the exit
 * in that country's NAT64, so this is the user-facing "exit country" for gool.
 */
enum class Nat64Setting(val cliValue: String?, val countryCode: String?) {
    /** Let the core pick one of the four countries, falling back to a direct dial. */
    AUTO(null, null),
    NETHERLANDS("NL", "NL"),
    BRITAIN("GB", "GB"),
    FINLAND("FI", "FI"),
    UNITED_STATES("US", "US"),
}

/**
 * `--masque-sni`: the TLS server name(s) put in the MASQUE ClientHello.
 *
 * [AUTO] means "send no flag", which keeps the core's rotating Cloudflare list. The value is
 * always a comma-separated list of validated DNS names.
 */
object MasqueSni {

    /** Returns null for "auto", otherwise a trimmed, de-duplicated, lower-case name list. */
    fun normalize(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.equals("auto", ignoreCase = true)) return null
        return value.split(',')
            .map { it.trim().lowercase().removeSuffix(".") }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")
    }

    /** A human-readable problem, or null when the value is acceptable to the core. */
    fun problem(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.equals("auto", ignoreCase = true)) return null
        val parts = value.split(',')
        if (parts.any { it.isBlank() }) return "The SNI list contains an empty name"
        if (parts.any { it.trim().equals("auto", ignoreCase = true) }) {
            return "Auto cannot be combined with explicit SNI names"
        }
        for (part in parts) {
            val name = part.trim().removeSuffix(".")
            if (!validDomain(name)) return "$part is not a domain name"
        }
        return null
    }

    /**
     * Mirrors the core's `valid_domain`: ASCII labels of letters, digits, `-` and `_`, at most
     * 253 bytes in total, and not an IP address. Anything the core's byte-oriented parser would
     * reject must be rejected here too, or the tunnel stops at startup.
     */
    private fun validDomain(name: String): Boolean {
        if (name.isEmpty() || name.length > 253) return false
        if (name.parseIpv4OrIpv6()) return false
        return name.split('.').all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.all { c ->
                    c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_'
                }
        }
    }

    private fun String.parseIpv4OrIpv6(): Boolean =
        Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(this) || contains(':')
}

/** How an organization's Zero Trust team is signed in to. */
enum class ZeroTrustAuth { NONE, SERVICE_TOKEN, ACCESS_TOKEN }

/**
 * Cloudflare Zero Trust (WARP for organizations): `--team` plus one headless sign-in method.
 *
 * Email one-time codes are deliberately not offered here: the core asks for the code on stdin,
 * and this app has no terminal to answer on. A service token is the stable choice for a phone;
 * an existing enrolment JWT also works until it expires.
 *
 * Secrets are never put on the command line. [AetherArgs.environment] hands them to the child
 * process through its environment instead.
 */
data class ZeroTrustSettings(
    val team: String? = null,
    val auth: ZeroTrustAuth = ZeroTrustAuth.NONE,
    val clientId: String? = null,
    val clientSecret: String? = null,
    val accessToken: String? = null,
    /** Send HTTP/HTTPS through the organization's Gateway proxy (off by default). */
    val gateway: Boolean = false,
) {
    val enabled: Boolean get() = !team.isNullOrBlank()

    /** A team name reduced to the form the core expects, or null when it is not usable. */
    val normalizedTeam: String?
        get() = normalizeTeam(team)

    fun validate(): String? {
        if (!enabled) {
            return if (auth == ZeroTrustAuth.NONE) null else "Enter a Zero Trust team name"
        }
        val team = normalizedTeam ?: return "Enter a Zero Trust team name"
        if (auth == ZeroTrustAuth.NONE) return "Choose how to sign in to team $team"
        if (auth == ZeroTrustAuth.SERVICE_TOKEN) {
            if (clientId.isNullOrBlank()) return "Enter the service token client ID"
            if (clientSecret.isNullOrBlank()) return "Enter the service token client secret"
        }
        if (auth == ZeroTrustAuth.ACCESS_TOKEN && !looksLikeJwt(accessToken)) {
            return "Enter a valid Zero Trust enrolment token"
        }
        if (listOf(team, clientId, clientSecret, accessToken).any { it?.any(Char::isISOControl) == true }) {
            return "Zero Trust values cannot contain control characters"
        }
        return null
    }

    private fun looksLikeJwt(token: String?): Boolean {
        val value = token?.trim().orEmpty()
        if (value.length < 32) return false
        val parts = value.split('.')
        return parts.size == 3 && parts.all { it.isNotEmpty() } &&
            value.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
    }

    companion object {
        /**
         * Accepts what a user copies from the dashboard: `acme`,
         * `https://acme.cloudflareaccess.com/warp`, or the bare team domain.
         */
        fun normalizeTeam(raw: String?): String? {
            var value = raw?.trim()?.lowercase().orEmpty()
            if (value.isEmpty()) return null
            for (prefix in listOf("https://", "http://")) {
                if (value.startsWith(prefix)) {
                    value = value.removePrefix(prefix)
                    break
                }
            }
            value = value.trimEnd('/')
            value = value.substringBefore('/')
            // The core strips its team suffix even without a leading dot, so mirror that
            // exactly; anything it would reject must be rejected here, or the app shows a
            // team that the core ignores and silently falls back to personal WARP.
            if (value.endsWith(TEAM_SUFFIX)) {
                value = value.removeSuffix(TEAM_SUFFIX).trimEnd('.')
            }
            if (value.isEmpty()) return null
            if (!value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) {
                return null
            }
            return value
        }

        private const val TEAM_SUFFIX = "cloudflareaccess.com"
    }
}

/**
 * What "Smart" tries, in order. It walks down the list until one protocol connects and then
 * sticks with that one for the rest of the session, so a reconnect does not start over.
 */
object SmartPlan {
    val order: List<TunnelMode> = listOf(
        TunnelMode.MASQUE,
        TunnelMode.WIREGUARD,
        TunnelMode.GOOL,
        TunnelMode.MIM,
    )

    fun modeFor(attempt: Int): TunnelMode = order[attempt % order.size]
}

enum class Transport { HTTP3_QUIC, HTTP2_TCP }

/**
 * How hard the core looks for a working gateway before it gives up.
 * `--turbo` is fine on a permissive network and hopeless on a filtered one.
 */
enum class ScanMode(val cliFlag: String) {
    TURBO("--turbo"),
    BALANCED("--balanced"),
    THOROUGH("--thorough"),
    VERIFIED("--verified"),
    IRONCLAD("--ironclad"),
}

/**
 * How much the tunnel disguises itself (`--noize <profile>`).
 * [AUTO] passes no flag at all, which lets the core keep its per-mode default
 * (firewall for MASQUE, balanced for WireGuard and gool).
 */
enum class NoizeProfile(val cliValue: String?) {
    AUTO(null),
    OFF("off"),
    LIGHT("light"),
    FIREWALL("firewall"),
    BALANCED("balanced"),
    GFW("gfw"),
    AGGRESSIVE("aggressive"),
}

/** Which address family the core uses to reach the gateway (`-4`, `-6`, `--dual`). */
enum class IpVersion(val flag: String) {
    IPV4("-4"),
    IPV6("-6"),
    DUAL("--dual"),
}

data class VpnSettings(
    val mode: TunnelMode = TunnelMode.MASQUE,
    val transport: Transport = Transport.HTTP3_QUIC,
    val scan: ScanMode = ScanMode.TURBO,
    val noize: NoizeProfile = NoizeProfile.AUTO,
    val ip: IpVersion = IpVersion.IPV4,
    /** ISO-3166 alpha-2 egress region for `--psiphon-region`, or null for "let Psiphon pick". */
    val psiphonRegion: String? = null,
    /**
     * ISO-3166 alpha-2 country for `--handshake-via`, or null for a local HTTP/3 handshake.
     * The core starts Psiphon in that country, does the handshake there and then moves the
     * connection to this line, so the exit stays foreign while the traffic goes direct.
     * HTTP/3 and a MASQUE-carrying mode are required; IPv6-only scanning is not supported.
     */
    val handshakeVia: String? = null,
    /** `--nat64` for gool modes; [Nat64Setting.AUTO] leaves the core's country rotation on. */
    val nat64: Nat64Setting = Nat64Setting.AUTO,
    /** `--masque-sni`: null for the core's automatic name rotation, else a validated name list. */
    val masqueSni: String? = null,
    /** Cloudflare Zero Trust team and headless sign-in; off by default. */
    val zeroTrust: ZeroTrustSettings = ZeroTrustSettings(),
) {
    /** Whether a foreign HTTP/3 handshake can be requested for this exact combination. */
    val canUseForeignHandshake: Boolean
        get() = mode.usesMasque && transport == Transport.HTTP3_QUIC && ip != IpVersion.IPV6

    /** Whether `--handshake-via` will actually be handed to the core for this session. */
    val foreignHandshakeActive: Boolean
        get() = canUseForeignHandshake && handshakeVia != null

    /**
     * Returns an error message, or null when the combination is valid.
     *
     * Transport is deliberately not validated against the mode: it is only emitted for a
     * MASQUE-based mode, and keeping the user's choice while they briefly select WireGuard means
     * switching back does not silently reset HTTP/2 to HTTP/3.
     */
    fun validate(): String? {
        // Psiphon only serves a fixed set of exits; asking for another one loops forever.
        if (mode.hasSelectableCountry && psiphonRegion != null &&
            !PsiphonCountries.supports(psiphonRegion)
        ) {
            return "Psiphon has no exit in ${psiphonRegion.uppercase()}"
        }

        val via = handshakeVia
        if (via != null) {
            if (!PsiphonCountries.supports(via)) {
                return "The foreign handshake has no exit in ${via.uppercase()}"
            }
            if (!mode.usesMasque) {
                return "The foreign handshake needs a MASQUE-based mode"
            }
            if (transport != Transport.HTTP3_QUIC) {
                return "The foreign handshake needs HTTP/3"
            }
            if (ip == IpVersion.IPV6) {
                return "The foreign handshake needs IPv4"
            }
        }

        MasqueSni.problem(masqueSni)?.let { return it }
        zeroTrust.validate()?.let { return it }
        return null
    }
}

/**
 * The defaults a brand-new install starts with, matching the Aether 2.5.0 core's own defaults
 * except for Smart's transport: HTTP/2 is what gets through the filtered networks this app
 * targets, while HTTP/3 is the core's plain-MASQUE default.
 *
 * [VpnSettings] itself keeps the pre-1.4 fallbacks on purpose. An upgraded installation whose
 * user never touched a setting must keep behaving exactly as before; only
 * [com.aethershield.data.SettingsRepository] decides whether these values are seeded.
 */
object FirstInstallDefaults {
    val settings: VpnSettings = VpnSettings(
        mode = TunnelMode.SMART,
        transport = Transport.HTTP2_TCP,
        scan = ScanMode.BALANCED,
        noize = NoizeProfile.AUTO,
        ip = IpVersion.IPV4,
        psiphonRegion = null,
    )
}

/**
 * ISO-3166 alpha-2 → regional indicator letters, which render as the country's flag.
 * Anything that is not two ASCII letters comes back untouched, so a bad value can never
 * print control characters.
 */
fun flagEmoji(countryCode: String): String {
    val code = countryCode.uppercase()
    if (code.length != 2 || code.any { it !in 'A'..'Z' }) return ""
    return code.map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("")
}

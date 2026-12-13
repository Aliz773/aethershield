package com.aethershield.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The flags are the whole contract with the core: a wrong or missing one either makes it
 * prompt on a stdin that does not exist, or silently ignores the user's choice.
 */
class AetherArgsTest {

    private fun args(
        settings: VpnSettings,
        port: Int = 19_000,
        layerPort: Int = 19_001,
        psiphon: String? = null,
        nativeLibDir: String? = null,
    ): List<String> = AetherArgs.build(settings, port, layerPort, psiphon, nativeLibDir)

    private fun List<String>.valueOf(flag: String): String {
        val i = indexOf(flag)
        assertTrue("expected $flag in $this", i >= 0)
        return this[i + 1]
    }

    @Test
    fun defaultsAreFullySpecifiedSoTheCoreNeverAsksAQuestion() {
        val a = args(VpnSettings())

        assertTrue(a.contains("--masque"))
        assertTrue(a.contains("--h3"))
        assertTrue(a.contains("--turbo"))
        assertTrue(a.contains("-4"))
        assertTrue(a.contains("--quick-reconnect"))
        assertEquals("127.0.0.1:19000", a.valueOf("--bind"))
        assertFalse("obfuscation is left to the core unless asked", a.contains("--noize"))
        assertFalse("no layer, no second listener", a.contains("--tor-bind"))
    }

    @Test
    fun everySettingReachesTheCommandLine() {
        val a = args(
            VpnSettings(
                mode = TunnelMode.GOOL,
                transport = Transport.HTTP2_TCP,
                scan = ScanMode.THOROUGH,
                noize = NoizeProfile.GFW,
                ip = IpVersion.DUAL,
            )
        )

        assertTrue(a.contains("--gool"))
        assertTrue(a.contains("--h2"))
        assertFalse(a.contains("--h3"))
        assertTrue(a.contains("--thorough"))
        assertFalse(a.contains("--turbo"))
        assertTrue(a.contains("--dual"))
        assertFalse(a.contains("-4"))
        assertEquals("gfw", a.valueOf("--noize"))
    }

    @Test
    fun wireGuardModesDoNotGetAMasqueTransportFlag() {
        val a = args(VpnSettings(mode = TunnelMode.WIREGUARD))

        assertTrue(a.contains("--wg"))
        assertFalse(a.contains("--h2"))
        assertFalse(a.contains("--h3"))
    }

    @Test
    fun turningObfuscationOffIsPassedExplicitlyRatherThanOmitted() {
        val a = args(VpnSettings(noize = NoizeProfile.OFF))

        assertEquals("off", a.valueOf("--noize"))
    }

    @Test
    fun theBindPortIsAlwaysTheOneThatWasChosen() {
        val a = args(VpnSettings(), port = 41_234)

        assertEquals("127.0.0.1:41234", a.valueOf("--bind"))
    }

    @Test
    fun everyScanModeHasItsOwnVerifiedFlag() {
        val expected = mapOf(
            ScanMode.TURBO to "--turbo",
            ScanMode.BALANCED to "--balanced",
            ScanMode.THOROUGH to "--thorough",
            ScanMode.VERIFIED to "--verified",
            ScanMode.IRONCLAD to "--ironclad",
        )
        expected.forEach { (mode, flag) ->
            val a = args(VpnSettings(scan = mode))
            assertTrue("$mode should pass $flag", a.contains(flag))
        }
    }

    @Test
    fun torOnlyRunsNoTunnelSoItGetsNoGatewayFlags() {
        val a = args(VpnSettings(mode = TunnelMode.TOR_ONLY))

        assertTrue(a.contains("--tor-only"))
        assertEquals("the proxy still needs its port", "127.0.0.1:19000", a.valueOf("--bind"))
        assertFalse("no masque carrier is involved", a.contains("--h3"))
        assertFalse(a.contains("--h2"))
        assertFalse("nothing to scan for", a.contains("--turbo"))
        assertFalse(a.contains("-4"))
        assertFalse(a.contains("--quick-reconnect"))
    }

    @Test
    fun aPsiphonRegionBecomesTheRegionFlag() {
        val a = args(VpnSettings(mode = TunnelMode.GOOL_PSIPHON, psiphonRegion = "de"))

        assertEquals("codes are normalised", "DE", a.valueOf("--psiphon-region"))
    }

    @Test
    fun aRegionIsOnlyMeaningfulForPsiphonModes() {
        val plain = args(VpnSettings(mode = TunnelMode.MASQUE, psiphonRegion = "DE"))

        assertFalse("a WARP exit is whatever edge the scan found", plain.contains("--psiphon-region"))
    }

    @Test
    fun noRegionMeansLetPsiphonPick() {
        val a = args(VpnSettings(mode = TunnelMode.GOOL_PSIPHON, psiphonRegion = null))

        assertFalse(a.contains("--psiphon-region"))
    }

    @Test
    fun everyModeExceptSmartProducesAFullCommandLine() {
        TunnelMode.entries.filter { it != TunnelMode.SMART }.forEach { mode ->
            val a = args(VpnSettings(mode = mode), psiphon = "/x/libpsiphon-tunnel-core.so")
            assertTrue("$mode must name its protocol", a.any { it.startsWith("--") })
            assertEquals("$mode must bind a proxy", "127.0.0.1:19000", a.valueOf("--bind"))
        }
    }

    @Test
    fun aTorLayerGetsItsOwnListenerPort() {
        val a = args(VpnSettings(mode = TunnelMode.MASQUE_TOR))

        assertTrue(a.contains("--masque"))
        assertTrue(a.contains("--tor"))
        assertFalse("the reverse variant would send traffic the other way",
            a.contains("--tor-reverse"))
        assertEquals("the layered exit must be named, not guessed",
            "127.0.0.1:19001", a.valueOf("--tor-bind"))
    }

    @Test
    fun theNativeLibraryDirectoryIsWhereLyrebirdIsFound() {
        val a = args(VpnSettings(mode = TunnelMode.MASQUE_TOR), nativeLibDir = "/data/app/lib")

        assertEquals("/data/app/lib", a.valueOf("--native-lib-dir"))
    }

    @Test
    fun aTransportChoiceSurvivesASwitchToWireGuardWithoutBecomingAFlag() {
        val a = args(
            VpnSettings(mode = TunnelMode.WIREGUARD, transport = Transport.HTTP2_TCP)
        )

        assertTrue(a.contains("--wg"))
        assertFalse("WireGuard has no MASQUE transport", a.contains("--h2"))
        assertFalse(a.contains("--h3"))
    }

    @Test
    fun aPsiphonLayerGetsItsBinaryAndItsPort() {
        val a = args(
            VpnSettings(mode = TunnelMode.GOOL_PSIPHON),
            psiphon = "/data/app/libpsiphon-tunnel-core.so",
        )

        assertTrue(a.contains("--gool"))
        assertTrue(a.contains("--psiphon"))
        assertEquals("127.0.0.1:19001", a.valueOf("--psiphon-bind"))
        assertEquals("/data/app/libpsiphon-tunnel-core.so", a.valueOf("--psiphon-bin"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun smartMustBeResolvedBeforeBuildingArgs() {
        AetherArgs.build(VpnSettings(mode = TunnelMode.SMART), 19_000)
    }

    @Test
    fun aForeignHandshakeNamesItsCountryAndThePsiphonHelper() {
        val a = args(
            VpnSettings(
                mode = TunnelMode.MASQUE,
                transport = Transport.HTTP3_QUIC,
                handshakeVia = "de",
            ),
            psiphon = "/data/app/libpsiphon-tunnel-core.so",
        )

        assertEquals("codes are normalised", "DE", a.valueOf("--handshake-via"))
        assertEquals(
            "the helper cannot be found on Android without being named",
            "/data/app/libpsiphon-tunnel-core.so",
            a.valueOf("--psiphon-bin"),
        )
    }

    @Test
    fun aForeignHandshakeIsNeverPassedWhereTheCoreRefusesIt() {
        val h2 = args(VpnSettings(transport = Transport.HTTP2_TCP, handshakeVia = "DE"))
        val v6 = args(VpnSettings(ip = IpVersion.IPV6, handshakeVia = "DE"))
        val wg = args(VpnSettings(mode = TunnelMode.WIREGUARD, handshakeVia = "DE"))

        assertFalse("HTTP/2 cannot hand a QUIC connection over", h2.contains("--handshake-via"))
        assertFalse("the handoff needs IPv4 gateways", v6.contains("--handshake-via"))
        assertFalse("WireGuard has no HTTP/3 hop", wg.contains("--handshake-via"))
    }

    @Test
    fun aGoolCountryBecomesTheNat64Flag() {
        val a = args(VpnSettings(mode = TunnelMode.GOOL, nat64 = Nat64Setting.BRITAIN))

        assertEquals("GB", a.valueOf("--nat64"))
    }

    @Test
    fun nat64IsOnlySentForGool() {
        val masque = args(VpnSettings(mode = TunnelMode.MASQUE, nat64 = Nat64Setting.FINLAND))
        val classic = args(VpnSettings(mode = TunnelMode.GOOL_CLASSIC, nat64 = Nat64Setting.UNITED_STATES))

        assertFalse("only gool dials through a NAT64", masque.contains("--nat64"))
        assertFalse("the classic gool has no NAT64 hop", classic.contains("--nat64"))
    }

    @Test
    fun anExplicitGoolCountryCoexistsWithAForeignHandshake() {
        val a = args(
            VpnSettings(
                mode = TunnelMode.GOOL,
                nat64 = Nat64Setting.NETHERLANDS,
                handshakeVia = "DE",
            )
        )

        assertEquals("the outer hop is handed over from Germany", "DE", a.valueOf("--handshake-via"))
        assertEquals("the inner hop still leaves through the Dutch NAT64", "NL", a.valueOf("--nat64"))
    }

    @Test
    fun masqueSniIsNormalisedAndOnlySentForMasqueModes() {
        val masque = args(
            VpnSettings(masqueSni = " WWW.Cloudflare.com, consumer-masque.cloudflareclient.com. ")
        )
        val wireguard = args(
            VpnSettings(mode = TunnelMode.WIREGUARD, masqueSni = "www.cloudflare.com")
        )

        assertEquals(
            "www.cloudflare.com,consumer-masque.cloudflareclient.com",
            masque.valueOf("--masque-sni"),
        )
        assertFalse("WireGuard has no MASQUE ClientHello", wireguard.contains("--masque-sni"))
    }

    @Test
    fun anInvalidSniListIsNeverHandedToTheCore() {
        val a = args(VpnSettings(masqueSni = "www.cloudflare.com, "))

        assertFalse(a.contains("--masque-sni"))
    }

    @Test
    fun zeroTrustKeepsSecretsOutOfArgvAndPutsThemInTheEnvironment() {
        val settings = VpnSettings(
            zeroTrust = ZeroTrustSettings(
                team = "https://Acme.cloudflareaccess.com/warp",
                auth = ZeroTrustAuth.SERVICE_TOKEN,
                clientId = "client-id",
                clientSecret = "client-secret",
                gateway = true,
            )
        )
        val a = args(settings)
        val env = AetherArgs.environment(settings)

        assertEquals("acme", a.valueOf("--team"))
        assertTrue(a.contains("--gateway"))
        assertFalse("a token must never be visible in the process list", a.contains("client-secret"))
        assertEquals("client-id", env["AETHER_ACCESS_CLIENT_ID"])
        assertEquals("client-secret", env["AETHER_ACCESS_CLIENT_SECRET"])
    }

    @Test
    fun anEnrolmentTokenAlsoGoesThroughTheEnvironment() {
        val token = "eyJhbGciOiJSUzI1NiJ9.eyJleHAiOjk5OTk5OTk5OTl9.c2lnbmF0dXJlLXZhbHVl"
        val settings = VpnSettings(
            zeroTrust = ZeroTrustSettings(
                team = "acme",
                auth = ZeroTrustAuth.ACCESS_TOKEN,
                accessToken = token,
            )
        )

        assertFalse(args(settings).contains(token))
        assertEquals(token, AetherArgs.environment(settings)["AETHER_ACCESS_TOKEN"])
    }

    @Test
    fun zeroTrustOffAddsNoFlagsAndNoEnvironment() {
        val a = args(VpnSettings())
        val env = AetherArgs.environment(VpnSettings())

        assertFalse(a.contains("--team"))
        assertFalse(a.contains("--gateway"))
        assertTrue(env.isEmpty())
    }

    @Test
    fun torOnlyDoesNotCarryATeamOrItsSecrets() {
        val settings = VpnSettings(
            mode = TunnelMode.TOR_ONLY,
            zeroTrust = ZeroTrustSettings(
                team = "acme",
                auth = ZeroTrustAuth.SERVICE_TOKEN,
                clientId = "client-id",
                clientSecret = "client-secret",
            ),
        )

        assertFalse(args(settings).contains("--team"))
        assertTrue(AetherArgs.environment(settings).isEmpty())
    }
}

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
}

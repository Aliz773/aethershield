package com.aethershield.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Aether 2.5.0 defaults apply to a new installation only. The legacy fallbacks in
 * [VpnSettings] must stay put, because an upgraded installation that never wrote a setting
 * keeps reading them.
 */
class FirstInstallDefaultsTest {

    @Test
    fun aNewInstallStartsSmartOnHttp2OverIpv4() {
        val d = FirstInstallDefaults.settings

        assertEquals(TunnelMode.SMART, d.mode)
        assertEquals(Transport.HTTP2_TCP, d.transport)
        assertEquals(ScanMode.BALANCED, d.scan)
        assertEquals(NoizeProfile.AUTO, d.noize)
        assertEquals(IpVersion.IPV4, d.ip)
        assertNull("Psiphon should choose its own exit", d.psiphonRegion)
    }

    @Test
    fun theSeededCombinationIsValid() {
        assertNull(FirstInstallDefaults.settings.validate())
    }

    @Test
    fun theLegacyFallbacksAreUntouchedForExistingInstalls() {
        val old = VpnSettings()

        assertEquals(TunnelMode.MASQUE, old.mode)
        assertEquals(Transport.HTTP3_QUIC, old.transport)
        assertEquals(ScanMode.TURBO, old.scan)
        assertEquals(NoizeProfile.AUTO, old.noize)
        assertEquals(IpVersion.IPV4, old.ip)
    }
}

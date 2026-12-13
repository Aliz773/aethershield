package com.aethershield.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Combinations the core would reject (or silently ignore) are stopped before it is started. */
class VpnSettingsValidationTest {

    @Test
    fun theExistingDefaultsStayValid() {
        assertNull(VpnSettings().validate())
        assertNull(FirstInstallDefaults.settings.validate())
    }

    @Test
    fun aForeignHandshakeIsValidOnlyForHttp3OverIpv4OnAMasqueMode() {
        val valid = VpnSettings(
            mode = TunnelMode.MASQUE,
            transport = Transport.HTTP3_QUIC,
            ip = IpVersion.IPV4,
            handshakeVia = "DE",
        )

        assertNull(valid.validate())
        assertNotNull(valid.copy(transport = Transport.HTTP2_TCP).validate())
        assertNotNull(valid.copy(ip = IpVersion.IPV6).validate())
        assertNotNull(valid.copy(mode = TunnelMode.WIREGUARD).validate())
        assertNotNull(valid.copy(mode = TunnelMode.SMART).validate())
    }

    @Test
    fun anUnsupportedHandshakeCountryIsRejectedLikeAPsiphonRegion() {
        val settings = VpnSettings(handshakeVia = "IR")

        assertNotNull(settings.validate())
    }

    @Test
    fun aForeignHandshakeAndACountryNat64CanBeCombined() {
        val settings = VpnSettings(
            mode = TunnelMode.GOOL,
            handshakeVia = "DE",
            nat64 = Nat64Setting.UNITED_STATES,
        )

        assertNull("the core hands over the outer hop and still uses the named NAT64", settings.validate())
    }

    @Test
    fun anInvalidSniListIsRejectedBeforeTheCoreSeesIt() {
        assertNotNull(VpnSettings(masqueSni = "www.cloudflare.com,,cdnjs.cloudflare.com").validate())
        assertNull(VpnSettings(masqueSni = "www.cloudflare.com,cdnjs.cloudflare.com").validate())
    }

    @Test
    fun nat64IsMeaninglessOutsideGoolButAcceptedOnGool() {
        val gool = VpnSettings(mode = TunnelMode.GOOL, nat64 = Nat64Setting.BRITAIN)
        val masque = VpnSettings(mode = TunnelMode.MASQUE, nat64 = Nat64Setting.BRITAIN)

        assertNull(gool.validate())
        assertNull("the core accepts a stored value and ignores it", masque.validate())
    }

    @Test
    fun zeroTrustProblemsSurfaceBeforeTheTunnelStarts() {
        val broken = VpnSettings(
            zeroTrust = ZeroTrustSettings(
                team = "acme",
                auth = ZeroTrustAuth.SERVICE_TOKEN,
                clientId = "id",
            )
        )

        assertNotNull(broken.validate())
        assertEquals("no flag is needed when Zero Trust is off", null, VpnSettings().zeroTrust.validate())
    }
}

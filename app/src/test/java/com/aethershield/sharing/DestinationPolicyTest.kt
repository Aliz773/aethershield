package com.aethershield.sharing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationPolicyTest {

    @Test
    fun publicDestinationsAreAllowed() {
        assertTrue(DestinationPolicy.isAllowed("1.1.1.1", 443))
        assertTrue(DestinationPolicy.isAllowed("8.8.8.8", 53))
        assertTrue(DestinationPolicy.isAllowed("2606:4700:4700::1111", 443))
    }

    @Test
    fun loopbackPrivateAndLinkLocalDestinationsAreBlocked() {
        listOf(
            "127.0.0.1",
            "127.10.20.30",
            "10.0.0.1",
            "172.16.0.1",
            "192.168.1.1",
            "169.254.1.1",
            "100.64.0.1",
            "0.0.0.0",
            "224.0.0.1",
            "::1",
            "fc00::1",
            "fe80::1",
            "ff02::1",
        ).forEach { address ->
            assertFalse("$address must be blocked", DestinationPolicy.isAllowed(address, 80))
        }
    }

    @Test
    fun localNamesAreBlockedWithoutResolvingThem() {
        assertFalse(DestinationPolicy.isAllowed("localhost", 8080))
        assertFalse(DestinationPolicy.isAllowed("localhost.", 8080))
        assertFalse(DestinationPolicy.isAllowed("printer.local", 80))
        assertFalse(DestinationPolicy.isAllowed("printer.local.", 80))
        assertFalse(DestinationPolicy.isAllowed("router.localhost", 80))
        assertFalse(DestinationPolicy.isAllowed("router", 80))
    }

    @Test
    fun ordinaryInternetNamesAreForwardedToTheTunnel() {
        // No local DNS lookup: the tunnel's exit resolves these names, as it already does
        // for the SOCKS5 listener. This keeps censored/poisoned local DNS out of the path.
        assertTrue(DestinationPolicy.isAllowed("www.instagram.com", 443))
        assertTrue(DestinationPolicy.isAllowed("example.com", 80))
    }

    @Test
    fun thePortMustBeUsable() {
        assertFalse(DestinationPolicy.isAllowed("1.1.1.1", 0))
        assertFalse(DestinationPolicy.isAllowed("1.1.1.1", -1))
        assertFalse(DestinationPolicy.isAllowed("1.1.1.1", 65_536))
    }
}

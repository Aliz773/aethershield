package com.aethershield.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HevForwarderTest {

    private val endpoint = EngineEndpoint("127.0.0.1", 18_190)

    @Test
    fun configUsesTheLargeMtuAndAWindowSizedTcpBuffer() {
        val yaml = HevForwarder.config(endpoint)

        assertEquals(
            """
            tunnel:
              mtu: 8500
              ipv4: 10.8.0.2
              ipv6: 'fc00::2'
            socks5:
              port: 18190
              address: 127.0.0.1
              udp: 'udp'
            misc:
              tcp-buffer-size: 131072
            """.trimIndent() + "\n",
            yaml,
        )
    }

    @Test
    fun theTunMtuAndForwarderMtuCannotDriftApart() {
        assertEquals(8500, HevForwarder.TUN_MTU)
    }

    @Test
    fun unlimitedSessionsStayUnlimitedAndNoSpeculativeFlagsAreAdded() {
        val yaml = HevForwarder.config(endpoint)

        assertFalse("max-session-count must stay at hev's unlimited default", yaml.contains("max-session-count"))
        assertFalse("pipelining was not requested", yaml.contains("pipeline"))
        assertFalse("TCP fast open was not requested", yaml.contains("tcp-fastopen"))
    }
}

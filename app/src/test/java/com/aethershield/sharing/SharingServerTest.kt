package com.aethershield.sharing

import com.aethershield.core.EngineEndpoint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * End-to-end check of the share proxy: a guest connects over SOCKS5 and over HTTP CONNECT,
 * and the bytes really reach a target socket through a stand-in for the tunnel.
 *
 * The proxy is plain java.net code, so this runs on the JVM with no phone involved.
 */
class SharingServerTest {

    private lateinit var echo: ServerSocket
    private lateinit var socks: ServerSocket
    private lateinit var sharing: SharingServer

    private val socksPort: Int get() = sharing.snapshot().socksPort
    private val httpPort: Int get() = sharing.snapshot().httpPort

    @Before
    fun setUp() {
        echo = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { acceptLoop(echo) { echoClient(it) } }

        socks = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { acceptLoop(socks) { fakeSocksUpstream(it) } }

        sharing = SharingServer(
            upstream = { EngineEndpoint("127.0.0.1", socks.localPort) },
            destinationAllowed = { _, _ -> true },
        )
        assertTrue(
            "share server must bind",
            sharing.start("127.0.0.1", 0, 0, TOKEN, requireSocksAuth = true),
        )
    }

    @After
    fun tearDown() {
        sharing.stop()
        runCatching { echo.close() }
        runCatching { socks.close() }
    }

    private fun acceptLoop(server: ServerSocket, handler: (Socket) -> Unit) {
        while (!server.isClosed) {
            val client = runCatching { server.accept() }.getOrNull() ?: break
            thread(isDaemon = true) { runCatching { handler(client) } }
        }
    }

    /** Echo target: whatever a guest sends comes straight back. */
    private fun echoClient(socket: Socket) {
        socket.use {
            val buffer = ByteArray(4096)
            while (true) {
                val read = it.getInputStream().read(buffer)
                if (read <= 0) break
                it.getOutputStream().write(buffer, 0, read)
                it.getOutputStream().flush()
            }
        }
    }

    /** Stands in for the Aether core: accepts one SOCKS5 CONNECT and pipes to the target. */
    private fun fakeSocksUpstream(client: Socket) {
        client.use { guest ->
            val input = guest.getInputStream()
            val output = guest.getOutputStream()

            val greeting = ByteArray(2)
            assertTrue(input.readFully(greeting))
            assertTrue(input.readFully(ByteArray(greeting[1].toInt())))
            output.write(byteArrayOf(5, 0))
            output.flush()

            val head = ByteArray(4)
            assertTrue(input.readFully(head))
            val host = when (head[3].toInt() and 0xff) {
                1 -> {
                    val raw = ByteArray(4)
                    input.readFully(raw)
                    InetAddress.getByAddress(raw).hostAddress.orEmpty()
                }
                3 -> {
                    val length = ByteArray(1)
                    input.readFully(length)
                    val raw = ByteArray(length[0].toInt())
                    input.readFully(raw)
                    String(raw)
                }
                else -> {
                    val raw = ByteArray(16)
                    input.readFully(raw)
                    InetAddress.getByAddress(raw).hostAddress.orEmpty()
                }
            }
            val portBytes = ByteArray(2)
            input.readFully(portBytes)
            val port = ((portBytes[0].toInt() and 0xff) shl 8) or (portBytes[1].toInt() and 0xff)

            val target = Socket()
            target.connect(InetSocketAddress(host, port), 2_000)
            output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            output.flush()

            val back = thread(isDaemon = true) {
                runCatching {
                    target.getInputStream().copyTo(output)
                    output.flush()
                }
                runCatching { target.close() }
            }
            runCatching {
                input.copyTo(target.getOutputStream())
                target.getOutputStream().flush()
            }
            runCatching { target.close() }
            back.join(1_000)
        }
    }

    private fun readHead(input: java.io.InputStream): String {
        val builder = StringBuilder()
        while (!builder.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0) break
            builder.append(byte.toChar())
        }
        return builder.toString()
    }

    private fun openHttpTunnel(): Socket {
        val guest = Socket("127.0.0.1", httpPort)
        try {
            guest.soTimeout = 5_000
            val target = "127.0.0.1:${echo.localPort}"
            // Deliberately no Proxy-Authorization: HTTP must stay open even when SOCKS5
            // has a password.
            val request = "CONNECT $target HTTP/1.1\r\n" +
                "Host: $target\r\n" +
                "User-Agent: Mozilla/5.0 (Linux; Android 13; Pixel 7) Chrome/119\r\n\r\n"
            guest.getOutputStream().write(request.toByteArray())
            guest.getOutputStream().flush()
            val head = readHead(guest.getInputStream())
            assertTrue("expected 200, got: $head", head.contains("200 Connection Established"))
            return guest
        } catch (failure: Throwable) {
            runCatching { guest.close() }
            throw failure
        }
    }

    private fun openSocksTunnel(): Socket {
        val guest = Socket("127.0.0.1", socksPort)
        try {
            guest.soTimeout = 5_000
            val out = guest.getOutputStream()
            val input = guest.getInputStream()

            out.write(byteArrayOf(5, 1, 2))
            out.flush()
            val greeting = ByteArray(2)
            assertTrue(input.readFully(greeting))
            assertEquals("username/password must be selected", 2, greeting[1].toInt())

            out.write(byteArrayOf(1, 6) + "aether".toByteArray())
            out.write(byteArrayOf(TOKEN.length.toByte()) + TOKEN.toByteArray())
            out.flush()
            val authReply = ByteArray(2)
            assertTrue(input.readFully(authReply))
            assertEquals("token accepted", 0, authReply[1].toInt())

            val address = InetAddress.getByName("127.0.0.1").address
            val port = echo.localPort
            out.write(
                byteArrayOf(5, 1, 0, 1) + address +
                    byteArrayOf((port shr 8).toByte(), port.toByte())
            )
            out.flush()
            val reply = ByteArray(10)
            assertTrue(input.readFully(reply))
            assertEquals("CONNECT granted", 0, reply[1].toInt())
            return guest
        } catch (failure: Throwable) {
            runCatching { guest.close() }
            throw failure
        }
    }

    private fun roundTrip(guest: Socket, payload: String) {
        val bytes = payload.toByteArray()
        guest.getOutputStream().write(bytes)
        guest.getOutputStream().flush()
        val echoed = ByteArray(bytes.size)
        assertTrue("echo timed out", guest.getInputStream().readFully(echoed))
        assertEquals(payload, String(echoed))
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(25)
        }
        assertTrue(what, condition())
    }

    @Test
    fun aSocks5GuestReachesTheTargetAndIsListed() {
        Socket("127.0.0.1", socksPort).use { guest ->
            guest.soTimeout = 5_000
            val out = guest.getOutputStream()
            val input = guest.getInputStream()

            out.write(byteArrayOf(5, 1, 2))
            out.flush()
            val greeting = ByteArray(2)
            assertTrue(input.readFully(greeting))
            assertEquals("username/password must be selected", 2, greeting[1].toInt())

            // RFC 1929: version 1, username length + bytes, password length + bytes.
            out.write(byteArrayOf(1, 6) + "aether".toByteArray())
            out.write(byteArrayOf(TOKEN.length.toByte()) + TOKEN.toByteArray())
            out.flush()
            val authReply = ByteArray(2)
            assertTrue(input.readFully(authReply))
            assertEquals("token accepted", 0, authReply[1].toInt())

            val address = InetAddress.getByName("127.0.0.1").address
            val port = echo.localPort
            out.write(
                byteArrayOf(5, 1, 0, 1) + address +
                    byteArrayOf((port shr 8).toByte(), port.toByte())
            )
            out.flush()
            val reply = ByteArray(10)
            assertTrue(input.readFully(reply))
            assertEquals("CONNECT granted", 0, reply[1].toInt())

            out.write("hello".toByteArray())
            out.flush()
            val echoed = ByteArray(5)
            assertTrue(input.readFully(echoed))
            assertEquals("hello", String(echoed))

            // The client can read the echo before the relay has finished incrementing its
            // counters; CI scheduling makes that window easy to hit.
            waitFor("bytes are counted") {
                val client = sharing.snapshot().clients.singleOrNull()
                client != null && client.upBytes >= 5 && client.downBytes >= 5
            }

            val clients = sharing.snapshot().clients
            assertEquals(1, clients.size)
            assertEquals("SOCKS5", clients[0].protocol)
            assertEquals(ClientOs.UNKNOWN, clients[0].os)
        }
    }

    @Test
    fun anHttpGuestConnectsAndItsOperatingSystemIsGuessed() {
        Socket("127.0.0.1", httpPort).use { guest ->
            guest.soTimeout = 5_000
            val out = guest.getOutputStream()
            val input = guest.getInputStream()

            val target = "127.0.0.1:${echo.localPort}"
            val request = "CONNECT $target HTTP/1.1\r\n" +
                "Host: $target\r\n" +
                "User-Agent: Mozilla/5.0 (Linux; Android 13; Pixel 7) Chrome/119\r\n\r\n"
            out.write(request.toByteArray())
            out.flush()

            val head = readHead(input)
            assertTrue("expected 200, got: $head", head.contains("200 Connection Established"))

            out.write("ping".toByteArray())
            out.flush()
            val echoed = ByteArray(4)
            assertTrue(input.readFully(echoed))
            assertEquals("ping", String(echoed))

            val clients = sharing.snapshot().clients
            assertEquals(1, clients.size)
            assertEquals("HTTP", clients[0].protocol)
            assertEquals(ClientOs.ANDROID, clients[0].os)
        }
    }

    /**
     * A browser or a whole-device proxy opens several short-lived TCP connections. They are
     * one guest device, so the screen must show one row with the sum, not one row per socket.
     */
    @Test
    fun allConnectionsFromOneDeviceShareOneAggregatedRow() {
        val firstHttp = openHttpTunnel()
        val secondHttp = openHttpTunnel()
        val socks = openSocksTunnel()
        try {
            roundTrip(firstHttp, "alpha") // 5 bytes
            roundTrip(secondHttp, "bravo-bravo") // 11 bytes
            roundTrip(socks, "charlie") // 7 bytes

            val total = 5L + 11L + 7L
            waitFor("per-device byte counters must include every connection") {
                val clients = sharing.snapshot().clients
                clients.size == 1 &&
                    clients[0].upBytes >= total &&
                    clients[0].downBytes >= total
            }

            val clients = sharing.snapshot().clients
            assertEquals("one row per guest device", 1, clients.size)
            assertEquals("HTTP + SOCKS5", clients[0].protocol)
            assertEquals(ClientOs.ANDROID, clients[0].os)
            assertEquals("Pixel 7", clients[0].deviceName)
            assertEquals("127.0.0.1", clients[0].address)
        } finally {
            runCatching { firstHttp.close() }
            runCatching { secondHttp.close() }
            runCatching { socks.close() }
        }
    }

    @Test
    fun withoutATunnelTheGuestIsToldTheUpstreamIsGone() {
        val offline = SharingServer(
            upstream = { null },
            destinationAllowed = { _, _ -> true },
        )
        assertTrue(offline.start("127.0.0.1", 0, 0, TOKEN, requireSocksAuth = true))
        try {
            Socket("127.0.0.1", offline.snapshot().httpPort).use { guest ->
                guest.soTimeout = 5_000
                guest.getOutputStream().write(
                    "CONNECT example.com:443 HTTP/1.1\r\nHost: example.com\r\n\r\n".toByteArray()
                )
                guest.getOutputStream().flush()
                val status = guest.getInputStream().bufferedReader().readLine()
                assertTrue("expected 502, got: $status", status.contains("502"))
            }
        } finally {
            offline.stop()
        }
    }

    @Test
    fun stoppingTheShareClosesTheListener() {
        val port = socksPort
        sharing.stop()

        assertTrue("not running after stop", !sharing.snapshot().running)
        assertFalse("SOCKS5 protection is off after stop", sharing.snapshot().socksAuth)
        assertNull("the token must be forgotten", sharing.snapshot().token)

        // close() is synchronous, but the OS can take a moment to stop completing a connect
        // that raced with it. Retry briefly instead of assuming the very next connect fails.
        var refused = false
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            refused = runCatching { Socket("127.0.0.1", port).close() }.isFailure
            if (refused) break
            Thread.sleep(25)
        }
        assertTrue("the port must stop accepting", refused)
    }

    /**
     * The default mode is what Android's whole-device Wi-Fi proxy needs: it can send only a
     * host and port, never Proxy-Authorization. This is the exact request it makes.
     */
    @Test
    fun anHttpGuestWithoutAPasswordReachesTheTargetInWholeDeviceMode() {
        val open = SharingServer(
            upstream = { EngineEndpoint("127.0.0.1", socks.localPort) },
            destinationAllowed = { _, _ -> true },
        )
        // No requireSocksAuth argument: the default must leave both proxies open.
        assertTrue(open.start("127.0.0.1", 0, 0))
        try {
            assertFalse("open mode does not protect SOCKS5 either", open.snapshot().socksAuth)
            assertNull("open mode has no token to show", open.snapshot().token)
            Socket("127.0.0.1", open.snapshot().httpPort).use { guest ->
                guest.soTimeout = 5_000
                val target = "127.0.0.1:${echo.localPort}"
                guest.getOutputStream().write(
                    "CONNECT $target HTTP/1.1\r\nHost: $target\r\n\r\n".toByteArray()
                )
                guest.getOutputStream().flush()

                val head = readHead(guest.getInputStream())
                assertTrue("expected 200, got: $head", head.contains("200 Connection Established"))

                guest.getOutputStream().write("whole-device".toByteArray())
                guest.getOutputStream().flush()
                val echoed = ByteArray("whole-device".length)
                assertTrue(guest.getInputStream().readFully(echoed))
                assertEquals("whole-device", String(echoed))
            }
        } finally {
            open.stop()
        }
    }

    /**
     * Some clients write the first TLS/request bytes together with the CONNECT head instead
     * of waiting for 200. Those bytes can already sit in the server's BufferedInputStream, so
     * the relay must keep using that stream rather than re-reading the raw socket.
     */
    @Test
    fun payloadSentTogetherWithTheHttpHeadIsNotLost() {
        Socket("127.0.0.1", httpPort).use { guest ->
            guest.soTimeout = 5_000
            val target = "127.0.0.1:${echo.localPort}"
            val payload = "early-bytes"
            val request = "CONNECT $target HTTP/1.1\r\n" +
                "Host: $target\r\n\r\n" +
                payload
            guest.getOutputStream().write(request.toByteArray())
            guest.getOutputStream().flush()

            val head = readHead(guest.getInputStream())
            assertTrue("expected 200, got: $head", head.contains("200 Connection Established"))
            val echoed = ByteArray(payload.length)
            assertTrue("early payload must reach the tunnel", guest.getInputStream().readFully(echoed))
            assertEquals(payload, String(echoed))
        }
    }

    /**
     * The switch only protects SOCKS5. An HTTP guest that sends no credentials must still
     * get through while SOCKS5 auth is on, or Android's whole-device Wi-Fi proxy breaks.
     */
    @Test
    fun httpStaysOpenWhileSocks5HasAPassword() {
        assertTrue("this fixture has SOCKS5 auth on", sharing.snapshot().socksAuth)
        Socket("127.0.0.1", httpPort).use { guest ->
            guest.soTimeout = 5_000
            val target = "127.0.0.1:${echo.localPort}"
            guest.getOutputStream().write(
                "CONNECT $target HTTP/1.1\r\nHost: $target\r\n\r\n".toByteArray()
            )
            guest.getOutputStream().flush()

            val head = readHead(guest.getInputStream())
            assertTrue("expected 200, got: $head", head.contains("200 Connection Established"))
            roundTrip(guest, "http-is-open")
        }
    }

    @Test
    fun changingSocksAuthDoesNotRestartTheHttpListener() {
        val open = SharingServer(
            upstream = { EngineEndpoint("127.0.0.1", socks.localPort) },
            destinationAllowed = { _, _ -> true },
        )
        assertTrue(open.start("127.0.0.1", 0, 0))
        try {
            Socket("127.0.0.1", open.snapshot().httpPort).use { guest ->
                guest.soTimeout = 5_000
                val target = "127.0.0.1:${echo.localPort}"
                guest.getOutputStream().write(
                    "CONNECT $target HTTP/1.1\r\nHost: $target\r\n\r\n".toByteArray()
                )
                guest.getOutputStream().flush()
                val head = readHead(guest.getInputStream())
                assertTrue("expected 200, got: $head", head.contains("200 Connection Established"))

                open.setSocksAuth(true)
                assertTrue(open.snapshot().socksAuth)
                assertNotNull("turning auth on must create a token", open.snapshot().token)
                roundTrip(guest, "not-interrupted")
            }

            Socket("127.0.0.1", open.snapshot().socksPort).use { guest ->
                guest.soTimeout = 5_000
                guest.getOutputStream().write(byteArrayOf(5, 1, 0))
                guest.getOutputStream().flush()
                val greeting = ByteArray(2)
                assertTrue(guest.getInputStream().readFully(greeting))
                assertEquals(
                    "a new no-auth SOCKS5 guest is rejected",
                    0xFF,
                    greeting[1].toInt() and 0xff,
                )
            }

            open.setSocksAuth(false)
            assertFalse(open.snapshot().socksAuth)
            assertNull("turning auth off forgets the token", open.snapshot().token)

            Socket("127.0.0.1", open.snapshot().socksPort).use { guest ->
                guest.soTimeout = 5_000
                guest.getOutputStream().write(byteArrayOf(5, 1, 0))
                guest.getOutputStream().flush()
                val greeting = ByteArray(2)
                assertTrue(guest.getInputStream().readFully(greeting))
                assertEquals(
                    "no-auth is offered again without a restart",
                    0,
                    greeting[1].toInt() and 0xff,
                )
            }
        } finally {
            open.stop()
        }
    }

    @Test
    fun aSocksGuestThatOnlyOffersNoAuthIsRejected() {
        Socket("127.0.0.1", socksPort).use { guest ->
            guest.soTimeout = 5_000
            guest.getOutputStream().write(byteArrayOf(5, 1, 0))
            guest.getOutputStream().flush()
            val greeting = ByteArray(2)
            assertTrue(guest.getInputStream().readFully(greeting))
            assertEquals("no acceptable methods", 0xFF, greeting[1].toInt() and 0xff)
        }
    }

    @Test
    fun theDefaultPolicyBlocksLocalDestinations() {
        val guarded = SharingServer(upstream = { EngineEndpoint("127.0.0.1", socks.localPort) })
        assertTrue(guarded.start("127.0.0.1", 0, 0, TOKEN, requireSocksAuth = true))
        try {
            Socket("127.0.0.1", guarded.snapshot().socksPort).use { guest ->
                guest.soTimeout = 5_000
                val out = guest.getOutputStream()
                val input = guest.getInputStream()
                out.write(byteArrayOf(5, 1, 2))
                out.flush()
                assertTrue(input.readFully(ByteArray(2)))
                out.write(byteArrayOf(1, 6) + "aether".toByteArray())
                out.write(byteArrayOf(TOKEN.length.toByte()) + TOKEN.toByteArray())
                out.flush()
                assertTrue(input.readFully(ByteArray(2)))

                val address = InetAddress.getByName("127.0.0.1").address
                val port = echo.localPort
                out.write(
                    byteArrayOf(5, 1, 0, 1) + address +
                        byteArrayOf((port shr 8).toByte(), port.toByte())
                )
                out.flush()
                val reply = ByteArray(10)
                assertTrue(input.readFully(reply))
                assertEquals("destination must be blocked", 2, reply[1].toInt())
            }
        } finally {
            guarded.stop()
        }
    }

    private companion object {
        /** Long enough for the token card and short enough to type; matches the server. */
        const val TOKEN = "testtoken"
    }
}

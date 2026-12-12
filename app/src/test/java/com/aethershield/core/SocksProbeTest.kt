package com.aethershield.core

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * The latency probe trusts a SOCKS5 reply only if both the greeting and the CONNECT
 * response carry version 5. A fake local listener makes that contract testable without
 * a real tunnel.
 */
class SocksProbeTest {

    @Test
    fun aValidHandshakeIsTimed() {
        withFakeProxy(replyVersion = 5) { port ->
            assertNotNull(
                SocksProbe.connectMillis(
                    host = "127.0.0.1",
                    port = port,
                    targetHost = "1.1.1.1",
                    targetPort = 443,
                    timeoutMs = 2_000,
                )
            )
        }
    }

    @Test
    fun aGreetingWithTheWrongVersionIsRejected() {
        withFakeProxy(replyVersion = 4) { port ->
            assertNull(
                SocksProbe.connectMillis(
                    host = "127.0.0.1",
                    port = port,
                    targetHost = "1.1.1.1",
                    targetPort = 443,
                    timeoutMs = 2_000,
                )
            )
        }
    }

    private fun withFakeProxy(replyVersion: Int, block: (Int) -> Unit) {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true, name = "fake-socks") {
            runCatching {
                server.accept().use { client ->
                    val input = client.getInputStream()
                    val output = client.getOutputStream()
                    readFully(input, ByteArray(3)) // greeting: VER, NMETHODS, METHODS
                    output.write(byteArrayOf(replyVersion.toByte(), 0))
                    output.flush()
                    if (replyVersion == 5) {
                        readFully(input, ByteArray(10)) // CONNECT + IPv4 literal + port
                        output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                        output.flush()
                    }
                }
            }
        }
        try {
            block(server.localPort)
        } finally {
            server.close()
            worker.join(2_000)
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n <= 0) return
            read += n
        }
    }
}

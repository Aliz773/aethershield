package com.aethershield.core

import android.content.Context
import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * TUN -> SOCKS5 forwarder using hev-socks5-tunnel.
 *
 * The descriptor stays owned by the VpnService: hev keeps a foreign fd rather than closing
 * it, so the same TUN can be handed back after a reconnect.
 */
class HevForwarder(private val context: Context) : TunForwarder {

    @Volatile
    private var running = false

    override suspend fun start(tun: ParcelFileDescriptor, endpoint: EngineEndpoint) =
        withContext(Dispatchers.IO) {
            stop() // never leave a previous run holding a socket or a stale endpoint
            val cfg = File(context.filesDir, "hev.yml")
            cfg.writeText(config(endpoint))
            try {
                if (!TProxyService.TProxyStartService(cfg.absolutePath, tun.fd)) {
                    throw EngineUnavailableException("hev-socks5-tunnel refused to start")
                }
                running = true
                delay(400) // give its worker thread a moment, then check it is really alive
                if (!TProxyService.TProxyIsRunning()) {
                    throw EngineUnavailableException("hev-socks5-tunnel stopped right after start")
                }
            } catch (e: LinkageError) {
                // library missing / wrong ABI / JNI class name mismatch
                throw EngineUnavailableException(
                    "cannot load libhev-socks5-tunnel.so (${e.javaClass.simpleName}: ${e.message})"
                )
            }
        }

    /**
     * Reads the tunnel's own byte counters (hev-jni.c packs them as
     * `[tx_packets, tx_bytes, rx_packets, rx_bytes]`, and in hev `tx` is what it read from
     * the TUN -- our upload -- while `rx` is what it wrote back -- our download).
     */
    override fun traffic(): TunCounters? {
        if (!running) return null
        return try {
            val stats = TProxyService.TProxyGetStats()
            if (stats.size < 4) null
            else TunCounters(upBytes = stats[1], downBytes = stats[3])
        } catch (_: LinkageError) {
            null
        }
    }

    override fun stop() {
        if (!running) return
        running = false
        try {
            TProxyService.TProxyStopService()
        } catch (_: LinkageError) {
        }
    }

    companion object {
        /**
         * One TUN packet can carry a whole 8 KiB segment, so the userspace TCP stacks move
         * roughly six times less per-packet overhead than at a 1500-byte MTU. The value is
         * shared with [com.aethershield.vpn.AetherShieldVpnService] because Android's TUN MTU
         * and hev's lwIP MTU must agree; mismatching them makes large packets get dropped.
         */
        const val TUN_MTU = 8500

        /**
         * lwIP in hev advertises a receive window of 16 * TCP_MSS (16 * 8191 = 131056 bytes).
         * hev's default 64 KiB buffer stalls that window at about 57 KiB; matching it here
         * lets one TCP stream fill the window instead of waiting for round trips. hev rounds
         * this down to a multiple of TCP_MSS itself (131072 -> 131056).
         */
        internal const val TCP_BUFFER_SIZE = 131_072

        /**
         * Both address families are configured. hev reads IPv6 packets from the same TUN fd
         * and CONNECTs to them through Aether's SOCKS5 listener, which supports IPv6
         * destinations. Keeping this in one place makes it testable on the JVM.
         */
        internal fun config(endpoint: EngineEndpoint): String =
            """
            tunnel:
              mtu: $TUN_MTU
              ipv4: 10.8.0.2
              ipv6: 'fc00::2'
            socks5:
              port: ${endpoint.port}
              address: ${endpoint.host}
              udp: 'udp'
            misc:
              tcp-buffer-size: $TCP_BUFFER_SIZE
            """.trimIndent() + "\n"
    }
}

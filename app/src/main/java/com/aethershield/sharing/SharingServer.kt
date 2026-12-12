package com.aethershield.sharing

import com.aethershield.core.EngineEndpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Shares the running tunnel with the local network. Each socket speaks exactly one protocol:
 * HTTP CONNECT on [SharingState.DEFAULT_HTTP_PORT], SOCKS5 on [SharingState.DEFAULT_SOCKS_PORT].
 *
 * The server binds only to the phone's Wi-Fi/hotspot address (not `0.0.0.0`), caps concurrent
 * clients, and stops as soon as the VPN leaves the Connected state.
 *
 * Password protection belongs to SOCKS5 only and is optional. The HTTP listener is always
 * open because Android's whole-device Wi-Fi proxy can send only a host and port, never a
 * username/password. Turning SOCKS5 auth on requires the one-time token shown in the app.
 * On a trusted Wi-Fi/hotspot, binding, destination policy, resource limits and the
 * VPN-disconnect stop remain in force for both listeners.
 *
 * [upstream] is read on every connection, so a reconnect to a new local port just works.
 */
class SharingServer(
    private val upstream: () -> EngineEndpoint?,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Injectable so the JVM tests can reach a loopback target; production blocks LAN/local. */
    private val destinationAllowed: (String, Int) -> Boolean = DestinationPolicy::isAllowed,
) {

    /**
     * Cumulative counters and metadata for one guest IP. A device normally opens many
     * short-lived proxy connections; they all point at the same [Device], so the UI keeps
     * one row and a running total instead of a new row per TCP connection.
     */
    private class Device(
        val id: Long,
        val address: String,
        val since: Long,
    ) {
        val up = AtomicLong()
        val down = AtomicLong()
        private val protocols = mutableSetOf<String>()
        private var userAgent: String? = null
        private var os = ClientOs.UNKNOWN
        private var model: String? = null

        @Synchronized
        fun observe(protocol: String, agent: String?) {
            protocols += protocol
            val candidateOs = ClientOs.fromUserAgent(agent)
            if (os == ClientOs.UNKNOWN && candidateOs != ClientOs.UNKNOWN) os = candidateOs
            val candidateModel = deviceName(agent)
            if (model == null && candidateModel != null) {
                model = candidateModel
                userAgent = agent
            } else if (userAgent == null && agent != null) {
                userAgent = agent
            }
        }

        @Synchronized
        fun toClient() = SharedClient(
            id = id,
            address = address,
            protocol = protocols.sorted().joinToString(" + "),
            os = os,
            userAgent = userAgent,
            deviceName = model,
            sinceElapsedRealtime = since,
            upBytes = up.get(),
            downBytes = down.get(),
        )
    }

    private class Session(val id: Long, val socket: Socket, val device: Device)

    private class AttemptWindow(var startedAt: Long, var count: Int)

    private val sessions = ConcurrentHashMap<Long, Session>()
    private val devices = ConcurrentHashMap<String, Device>()
    private val nextSessionId = AtomicLong(1)
    private val nextDeviceId = AtomicLong(1)
    private val activeConnections = AtomicInteger()
    private val failedAuth = ConcurrentHashMap<String, AttemptWindow>()
    private val random = SecureRandom()

    private val _state = MutableStateFlow(SharingState())
    val state: StateFlow<SharingState> = _state.asStateFlow()

    @Volatile
    private var httpServer: ServerSocket? = null

    @Volatile
    private var socksServer: ServerSocket? = null

    @Volatile
    private var boundHttp = SharingState.DEFAULT_HTTP_PORT

    @Volatile
    private var boundSocks = SharingState.DEFAULT_SOCKS_PORT

    @Volatile
    private var token: String? = null

    @Volatile
    private var requireSocksAuth = false

    @Volatile
    private var bindAddress: String? = null

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var statsThread: Thread? = null

    /** Live view for the UI; byte counters are read from the per-device aggregates. */
    fun snapshot(): SharingState = buildState()

    /**
     * Binds both documented ports on [address], which must be a Wi-Fi/hotspot address from
     * [NetworkAddresses]. A blank address is an error, not a silent `0.0.0.0` fallback.
     *
     * [requireSocksAuth] only protects the SOCKS5 listener. The HTTP listener is always
     * unauthenticated so an Android whole-device Wi-Fi proxy (host and port only) can use it.
     */
    @Synchronized
    fun start(
        address: String,
        httpPort: Int = SharingState.DEFAULT_HTTP_PORT,
        socksPort: Int = SharingState.DEFAULT_SOCKS_PORT,
        token: String = newToken(),
        requireSocksAuth: Boolean = false,
    ): Boolean {
        if (httpServer != null || socksServer != null) return true
        if (address.isBlank()) {
            lastError = "No Wi-Fi or hotspot address is available"
            publish()
            return false
        }
        return try {
            val http = bind(address, httpPort)
            val socks = try {
                bind(address, socksPort)
            } catch (e: IOException) {
                runCatching { http.close() }
                throw e
            }
            httpServer = http
            socksServer = socks
            boundHttp = http.localPort
            boundSocks = socks.localPort
            this.requireSocksAuth = requireSocksAuth
            this.token = if (requireSocksAuth) token.ifBlank { newToken() } else null
            failedAuth.clear()
            devices.clear()
            bindAddress = address
            lastError = null
            acceptLoop(http, "HTTP")
            acceptLoop(socks, "SOCKS5")
            startStats()
            publish()
            true
        } catch (e: IOException) {
            lastError = e.message
            httpServer = null
            socksServer = null
            this.token = null
            bindAddress = null
            publish()
            false
        }
    }

    /**
     * Applies the SOCKS5 password switch without restarting either listener. HTTP guests keep
     * their open connections, and the next SOCKS5 handshake sees the new requirement.
     */
    @Synchronized
    fun setSocksAuth(required: Boolean) {
        if (httpServer == null && socksServer == null) return
        requireSocksAuth = required
        token = if (required) token ?: newToken() else null
        failedAuth.clear()
        publish()
    }

    private fun bind(address: String, port: Int): ServerSocket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(address, port))
    }

    @Synchronized
    fun stop() {
        runCatching { httpServer?.close() }
        runCatching { socksServer?.close() }
        httpServer = null
        socksServer = null
        sessions.values.forEach { runCatching { it.socket.close() } }
        sessions.clear()
        devices.clear()
        statsThread?.interrupt()
        statsThread = null
        token = null
        requireSocksAuth = false
        bindAddress = null
        lastError = null
        failedAuth.clear()
        _state.value = SharingState(running = false, httpPort = boundHttp, socksPort = boundSocks)
    }

    private fun startStats() {
        if (statsThread != null) return
        val thread = Thread({
            try {
                while (true) {
                    publish()
                    Thread.sleep(STATS_INTERVAL_MS)
                }
            } catch (_: InterruptedException) {
                // stop() interrupted us
            }
        }, "share-stats").apply { isDaemon = true }
        statsThread = thread
        thread.start()
    }

    private fun buildState(): SharingState {
        val running = httpServer != null && socksServer != null
        return SharingState(
            running = running,
            httpPort = boundHttp,
            socksPort = boundSocks,
            socksAuth = requireSocksAuth,
            token = token,
            bindAddress = bindAddress,
            error = lastError,
            // Devices stay listed with their running total for the life of the share, even
            // while they are between short-lived connections. No stale rows after stop().
            clients = if (running) {
                devices.values.map { it.toClient() }.sortedBy { it.sinceElapsedRealtime }
            } else {
                emptyList()
            },
        )
    }

    private fun publish() {
        _state.value = buildState()
    }

    private fun acceptLoop(socket: ServerSocket, protocol: String) {
        Thread({
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                // The cap also bounds the number of handshake threads a slowloris can create.
                if (activeConnections.incrementAndGet() > MAX_CONNECTIONS) {
                    activeConnections.decrementAndGet()
                    runCatching { client.close() }
                    continue
                }
                Thread({
                    try {
                        serve(client, protocol)
                    } finally {
                        activeConnections.decrementAndGet()
                    }
                }, "share-client").apply { isDaemon = true }.start()
            }
        }, "share-accept").apply { isDaemon = true }.start()
    }

    private fun serve(client: Socket, forced: String?) {
        try {
            client.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream())

            input.mark(1)
            val first = input.read()
            input.reset()
            if (first < 0) return

            if (forced == "SOCKS5") {
                serveSocks(client, input, output)
            } else {
                val head = readHead(input) ?: return
                val parsed = HttpProxyRequest.parse(head)
                if (parsed == null) {
                    writeHttpError(output, 400, "Bad Request")
                    return
                }
                serveHttp(client, input, output, head, parsed)
            }
        } catch (_: IOException) {
            // a guest that walked away is not an error worth reporting
        } finally {
            runCatching { client.close() }
        }
    }

    // ---------------------------------------------------------------- SOCKS5

    private fun serveSocks(client: Socket, input: InputStream, output: OutputStream) {
        val remote = remoteAddress(client)
        if (requireSocksAuth && authBlocked(remote)) return

        val greeting = ByteArray(2)
        if (!input.readFully(greeting)) return
        if (greeting[0] != 5.toByte()) return
        val methodCount = greeting[1].toInt() and 0xff
        if (methodCount == 0) {
            output.write(byteArrayOf(5, 0xFF.toByte()))
            output.flush()
            if (requireSocksAuth) recordAuthFailure(remote)
            return
        }
        val methods = ByteArray(methodCount)
        if (!input.readFully(methods)) return

        // With the SOCKS5 password on, USERPASS is required even if the guest also offers
        // no-auth. With it off, no-auth is selected so OS-level proxies can connect.
        val selected = if (requireSocksAuth) 2.toByte() else 0.toByte()
        if (methods.none { it == selected }) {
            output.write(byteArrayOf(5, 0xFF.toByte()))
            output.flush()
            if (requireSocksAuth) recordAuthFailure(remote)
            return
        }
        output.write(byteArrayOf(5, selected))
        output.flush()

        if (requireSocksAuth) {
            val authHead = ByteArray(2)
            if (!input.readFully(authHead)) return
            if (authHead[0] != 1.toByte()) return
            val username = ByteArray(authHead[1].toInt() and 0xff).also { if (!input.readFully(it)) return }
            val length = ByteArray(1)
            if (!input.readFully(length)) return
            val password = ByteArray(length[0].toInt() and 0xff).also { if (!input.readFully(it)) return }

            val user = username.toString(Charsets.UTF_8)
            val pass = password.toString(Charsets.UTF_8)
            if (!authorized(user, pass)) {
                output.write(byteArrayOf(1, 1))
                output.flush()
                recordAuthFailure(remote)
                return
            }
            output.write(byteArrayOf(1, 0))
            output.flush()
            clearAuthFailures(remote)
        }

        val head = ByteArray(4)
        if (!input.readFully(head)) return
        if (head[0] != 5.toByte()) return
        val (host, addressField) = readSocksAddress(input, head[3]) ?: return
        val portBytes = ByteArray(2)
        if (!input.readFully(portBytes)) return
        val port = ((portBytes[0].toInt() and 0xff) shl 8) or (portBytes[1].toInt() and 0xff)

        if (head[1] != 1.toByte()) {
            output.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)) // command not supported
            output.flush()
            return
        }
        if (!destinationAllowed(host, port)) {
            output.write(byteArrayOf(5, 2, 0, 1, 0, 0, 0, 0, 0, 0)) // not allowed by ruleset
            output.flush()
            return
        }

        withSession(client, "SOCKS5", null) { session ->
            val upstreamSocket = openUpstream()
            if (upstreamSocket == null) {
                output.write(byteArrayOf(5, 1, 0, 1, 0, 0, 0, 0, 0, 0)) // general failure
                output.flush()
                return@withSession
            }
            try {
                val upstreamOut = upstreamSocket.getOutputStream()
                val upstreamIn = upstreamSocket.getInputStream()
                upstreamOut.write(byteArrayOf(5, 1, 0))
                upstreamOut.flush()
                val upstreamGreeting = ByteArray(2)
                if (!upstreamIn.readFully(upstreamGreeting)) return@withSession
                if (upstreamGreeting[0] != 5.toByte() || upstreamGreeting[1] != 0.toByte()) {
                    output.write(byteArrayOf(5, 1, 0, 1, 0, 0, 0, 0, 0, 0))
                    output.flush()
                    return@withSession
                }

                upstreamOut.write(head + addressField + portBytes)
                upstreamOut.flush()
                val reply = ByteArray(4)
                if (!upstreamIn.readFully(reply)) return@withSession
                if (reply[0] != 5.toByte()) return@withSession
                val replyLength = when (reply[3].toInt() and 0xff) {
                    1 -> 4
                    4 -> 16
                    3 -> {
                        val length = ByteArray(1)
                        if (!upstreamIn.readFully(length)) return@withSession
                        length[0].toInt() and 0xff
                    }
                    else -> return@withSession
                }
                val replyTail = ByteArray(replyLength + 2)
                if (!upstreamIn.readFully(replyTail)) return@withSession

                output.write(reply + replyTail)
                output.flush()
                if (reply[1] != 0.toByte()) return@withSession
                relay(client, input, upstreamSocket, session)
            } finally {
                runCatching { upstreamSocket.close() }
            }
        }
    }

    private fun readSocksAddress(input: InputStream, atyp: Byte): Pair<String, ByteArray>? {
        return when (atyp.toInt() and 0xff) {
            1 -> {
                val raw = ByteArray(4).also { if (!input.readFully(it)) return null }
                InetAddress.getByAddress(raw).hostAddress.orEmpty() to raw
            }
            4 -> {
                val raw = ByteArray(16).also { if (!input.readFully(it)) return null }
                InetAddress.getByAddress(raw).hostAddress.orEmpty() to raw
            }
            3 -> {
                val length = ByteArray(1).also { if (!input.readFully(it)) return null }
                val size = length[0].toInt() and 0xff
                if (size == 0) return null
                val raw = ByteArray(size).also { if (!input.readFully(it)) return null }
                raw.toString(Charsets.UTF_8) to (length + raw)
            }
            else -> null
        }
    }

    // ------------------------------------------------------------------ HTTP

    private fun serveHttp(
        client: Socket,
        input: InputStream,
        output: OutputStream,
        head: String,
        parsed: HttpProxyRequest.Parsed,
    ) {
        // No authentication here on purpose: Android's Wi-Fi proxy settings have no username
        // or password fields. The SOCKS5 password switch must never make HTTP guests fail.
        if (!destinationAllowed(parsed.host, parsed.port)) {
            writeHttpError(output, 403, "Destination not allowed")
            return
        }

        withSession(client, "HTTP", parsed.userAgent) { session ->
            val upstreamSocket = openUpstream()
            if (upstreamSocket == null) {
                writeHttpError(output, 502, "Tunnel is not connected")
                return@withSession
            }
            try {
                if (!socksConnect(upstreamSocket, parsed.host, parsed.port)) {
                    writeHttpError(output, 502, "Upstream refused")
                    return@withSession
                }

                if (parsed.originPath == null) {
                    output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                    output.flush()
                    relay(client, input, upstreamSocket, session)
                    return@withSession
                }

                // Plain http: rewrite the absolute URL to origin form and forward once. The
                // connection is closed afterwards so a reused socket can never reach a second host.
                val lines = head.trimEnd().split("\r\n")
                    .filterNot { it.startsWith("Proxy-", ignoreCase = true) }
                    .filterNot { it.startsWith("Connection:", ignoreCase = true) }
                    .toMutableList()
                lines[0] = "${parsed.method} ${parsed.originPath} HTTP/1.1"
                val rewritten = lines.joinToString("\r\n") + "\r\nConnection: close\r\n\r\n"
                upstreamSocket.getOutputStream().run {
                    write(rewritten.toByteArray())
                    flush()
                }
                relay(client, input, upstreamSocket, session)
            } finally {
                runCatching { upstreamSocket.close() }
            }
        }
    }

    private fun writeHttpError(output: OutputStream, code: Int, message: String) {
        runCatching {
            output.write(
                ("HTTP/1.1 $code $message\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    .toByteArray()
            )
            output.flush()
        }
    }

    // --------------------------------------------------------------- plumbing

    private fun withSession(
        client: Socket,
        protocol: String,
        userAgent: String?,
        block: (Session) -> Unit,
    ) {
        val session = register(client, protocol, userAgent)
        try {
            block(session)
        } finally {
            sessions.remove(session.id)
            publish()
        }
    }

    private fun register(client: Socket, protocol: String, userAgent: String?): Session {
        val address = remoteAddress(client)
        val device = devices.computeIfAbsent(address) {
            // Observe before insertion so a concurrent stats publish never sees an empty row.
            Device(nextDeviceId.getAndIncrement(), address, clock())
                .also { it.observe(protocol, userAgent) }
        }
        device.observe(protocol, userAgent)
        val session = Session(nextSessionId.getAndIncrement(), client, device)
        sessions[session.id] = session
        publish()
        return session
    }

    private fun remoteAddress(client: Socket): String =
        runCatching { client.inetAddress?.hostAddress }.getOrNull() ?: "unknown"

    private fun openUpstream(): Socket? {
        val endpoint = upstream() ?: return null
        return try {
            Socket().apply {
                connect(InetSocketAddress(endpoint.host, endpoint.port), CONNECT_TIMEOUT_MS)
                soTimeout = 0
            }
        } catch (_: IOException) {
            null
        }
    }

    /** SOCKS5 CONNECT to the tunnel. Returns only after a valid success reply. */
    private fun socksConnect(socket: Socket, host: String, port: Int): Boolean {
        val out = socket.getOutputStream()
        val input = socket.getInputStream()
        out.write(byteArrayOf(5, 1, 0))
        out.flush()
        val greeting = ByteArray(2)
        if (!input.readFully(greeting)) return false
        if (greeting[0] != 5.toByte() || greeting[1] != 0.toByte()) return false

        val address = socksAddress(host, port) ?: return false
        out.write(byteArrayOf(5, 1, 0) + address)
        out.flush()

        val reply = ByteArray(4)
        if (!input.readFully(reply)) return false
        if (reply[0] != 5.toByte() || reply[1] != 0.toByte()) return false
        val length = when (reply[3].toInt() and 0xff) {
            1 -> 4
            4 -> 16
            3 -> {
                val l = ByteArray(1)
                if (!input.readFully(l)) return false
                l[0].toInt() and 0xff
            }
            else -> return false
        }
        return input.readFully(ByteArray(length + 2))
    }

    private fun socksAddress(host: String, port: Int): ByteArray? {
        val portBytes = byteArrayOf((port shr 8).toByte(), port.toByte())
        val literal = runCatching { InetAddress.getByName(host) }.getOrNull()
        val isLiteral = ':' in host || (host.isNotBlank() && host.all { it.isDigit() || it == '.' })
        if (isLiteral && literal != null) {
            val atyp = if (literal is Inet6Address) 4 else 1
            return byteArrayOf(atyp.toByte()) + literal.address + portBytes
        }
        val name = host.toByteArray(Charsets.UTF_8)
        if (name.isEmpty() || name.size > 255) return null
        return byteArrayOf(3, name.size.toByte()) + name + portBytes
    }

    private fun relay(
        guest: Socket,
        guestInput: InputStream,
        upstreamSocket: Socket,
        session: Session,
    ) {
        // Both sides time out after five idle minutes; an idle proxy connection must not pin
        // a worker thread forever.
        runCatching { guest.soTimeout = IDLE_TIMEOUT_MS }
        runCatching { upstreamSocket.soTimeout = IDLE_TIMEOUT_MS }

        // Reuse the buffered stream that consumed the handshake. A client is allowed to send
        // the first payload bytes together with the request head; reading the raw socket here
        // would silently drop whatever the buffer had already read ahead.
        val uplink = Thread(
            { pump(guestInput, upstreamSocket.getOutputStream(), session.device.up) },
            "share-up",
        ).apply { isDaemon = true }
        uplink.start()

        pump(upstreamSocket.getInputStream(), guest.getOutputStream(), session.device.down)

        runCatching { guest.close() }
        runCatching { upstreamSocket.close() }
        runCatching { uplink.join(1_000) }
    }

    private fun pump(input: InputStream, output: OutputStream, counter: AtomicLong) {
        val buffer = ByteArray(32 * 1024)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                output.flush()
                counter.addAndGet(read.toLong())
            }
        } catch (_: IOException) {
            // either side closing, or the idle timeout, is the normal end of a proxied connection
        }
    }

    private fun readHead(input: InputStream): String? {
        val builder = StringBuilder()
        var lastFour = 0
        while (builder.length < MAX_HEAD_BYTES) {
            val byte = input.read()
            if (byte < 0) return null
            builder.append(byte.toChar())
            lastFour = (lastFour shl 8) or byte
            if (lastFour == 0x0d0a0d0a) return builder.toString()
        }
        return null
    }

    // ------------------------------------------------------------------- auth

    private fun authorized(user: String, pass: String): Boolean =
        user == SharingState.AUTH_USER && constantTimeEquals(pass, token.orEmpty())

    private fun constantTimeEquals(supplied: String, expected: String): Boolean =
        MessageDigest.isEqual(supplied.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))

    private fun authBlocked(remote: String): Boolean {
        val window = failedAuth[remote] ?: return false
        synchronized(window) {
            if (clock() - window.startedAt > AUTH_WINDOW_MS) {
                failedAuth.remove(remote, window)
                return false
            }
            return window.count >= MAX_AUTH_FAILURES
        }
    }

    private fun recordAuthFailure(remote: String) {
        val now = clock()
        failedAuth.compute(remote) { _, current ->
            if (current == null || now - current.startedAt > AUTH_WINDOW_MS) {
                AttemptWindow(now, 1)
            } else {
                synchronized(current) { current.count++ }
                current
            }
        }
    }

    private fun clearAuthFailures(remote: String) {
        failedAuth.remove(remote)
    }

    private fun newToken(): String =
        (1..TOKEN_LENGTH)
            .map { TOKEN_ALPHABET[random.nextInt(TOKEN_ALPHABET.length)] }
            .joinToString("")

    private companion object {
        const val HANDSHAKE_TIMEOUT_MS = 15_000
        const val CONNECT_TIMEOUT_MS = 8_000
        const val IDLE_TIMEOUT_MS = 300_000
        const val MAX_HEAD_BYTES = 16 * 1024
        const val MAX_CONNECTIONS = 16
        const val MAX_AUTH_FAILURES = 5
        const val AUTH_WINDOW_MS = 60_000L
        const val STATS_INTERVAL_MS = 1_000L
        const val TOKEN_LENGTH = 8
        const val TOKEN_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
    }
}

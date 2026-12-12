package com.aethershield.sharing

/** Which kind of device is behind a shared connection, guessed from its User-Agent. */
enum class ClientOs {
    ANDROID, IOS, WINDOWS, MACOS, LINUX, UNKNOWN;

    companion object {
        /**
         * Order matters: "Android" appears inside Chrome-on-Android strings that also say
         * "Linux", and iOS user agents also say "Mac OS X".
         */
        fun fromUserAgent(userAgent: String?): ClientOs {
            val ua = userAgent?.lowercase() ?: return UNKNOWN
            return when {
                "android" in ua -> ANDROID
                "iphone" in ua || "ipad" in ua || "ipod" in ua -> IOS
                "windows" in ua -> WINDOWS
                "macintosh" in ua || "mac os x" in ua -> MACOS
                "linux" in ua || "x11" in ua -> LINUX
                else -> UNKNOWN
            }
        }
    }
}

/**
 * The best name a proxy can give a device: a browser tells us its model in the user agent
 * ("...; Android 14; SM-S918B) ..."), and nothing else ever does. Null when it does not say.
 */
fun deviceName(userAgent: String?): String? {
    val ua = userAgent ?: return null
    Regex("\\(([^()]*)\\)").findAll(ua).forEach { match ->
        val inside = match.groupValues[1]
        val android = inside.substringAfter("Android", "")
        if (android.isNotEmpty()) {
            val model = android.substringAfter(';', "").substringBefore(';').trim()
                .substringBefore(" Build").trim()
            if (model.isNotEmpty()) return model
        }
    }
    return when {
        "iphone" in ua.lowercase() -> "iPhone"
        "ipad" in ua.lowercase() -> "iPad"
        "windows" in ua.lowercase() -> "Windows PC"
        "macintosh" in ua.lowercase() -> "Mac"
        "linux" in ua.lowercase() -> "Linux PC"
        else -> null
    }
}

/**
 * One guest device, aggregated across every HTTP/SOCKS connection it opened while sharing
 * was on. Byte counters are cumulative, so parallel browser connections do not add rows.
 */
data class SharedClient(
    val id: Long,
    val address: String,
    /** Protocols this device has used, for example `HTTP` or `HTTP + SOCKS5`. */
    val protocol: String,
    val os: ClientOs,
    val userAgent: String?,
    val deviceName: String? = null,
    val sinceElapsedRealtime: Long,
    val upBytes: Long,
    val downBytes: Long,
)

/** What the sharing screen shows. */
data class SharingState(
    val running: Boolean = false,
    val httpPort: Int = DEFAULT_HTTP_PORT,
    val socksPort: Int = DEFAULT_SOCKS_PORT,
    /**
     * True while SOCKS5 guests must present [token]. The HTTP listener never asks for a
     * password: Android's whole-device Wi-Fi proxy cannot send one.
     */
    val socksAuth: Boolean = false,
    /** The one-time SOCKS5 password. Null while [socksAuth] is false. */
    val token: String? = null,
    /** The Wi-Fi/hotspot address the sockets are actually bound to. */
    val bindAddress: String? = null,
    val error: String? = null,
    val clients: List<SharedClient> = emptyList(),
) {
    companion object {
        /** Fixed, documented ports: they are what a guest types into its proxy settings. */
        const val DEFAULT_HTTP_PORT = 8080
        const val DEFAULT_SOCKS_PORT = 1080
        const val AUTH_USER = "aether"
    }
}

/**
 * An HTTP proxy request line plus the headers we care about.
 *
 * Two forms reach us: `CONNECT host:443` (HTTPS, tunnelled raw) and an absolute URL
 * (`GET http://host/path`), which has to be rewritten to origin form before it is forwarded.
 */
internal object HttpProxyRequest {

    data class Parsed(
        val method: String,
        val host: String,
        val port: Int,
        /** Path plus query for the origin-form rewrite; null for CONNECT. */
        val originPath: String?,
        val userAgent: String?,
    )

    fun parse(head: String): Parsed? {
        val lines = head.split("\r\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val target = parts[1]

        val userAgent = lines.drop(1)
            .firstOrNull { it.startsWith("user-agent:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()

        return if (method == "CONNECT") {
            val (host, port) = splitHostPort(target, defaultPort = 443) ?: return null
            Parsed(method, host, port, originPath = null, userAgent = userAgent)
        } else {
            val url = target.removePrefix("http://")
            if (url == target) return null // only plain http can be rewritten
            val slash = url.indexOf('/')
            val authority = if (slash < 0) url else url.substring(0, slash)
            val path = if (slash < 0) "/" else url.substring(slash)
            val (host, port) = splitHostPort(authority, defaultPort = 80) ?: return null
            Parsed(method, host, port, originPath = path, userAgent = userAgent)
        }
    }

    /**
     * Accepts `host:port`, `host` (using [defaultPort]), and the bracketed IPv6 forms
     * `[2001:db8::1]:443` and `[2001:db8::1]`. An unbracketed IPv6 literal is rejected
     * because the last colon is genuinely ambiguous. Ports must be 1..65535.
     */
    internal fun splitHostPort(value: String, defaultPort: Int): Pair<String, Int>? {
        if (value.isBlank() || value.any { it.isWhitespace() }) return null

        val rawHost: String
        val portText: String?
        if (value.startsWith("[")) {
            val end = value.indexOf(']')
            if (end < 0) return null
            rawHost = value.substring(1, end)
            val rest = value.substring(end + 1)
            portText = when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> rest.substring(1)
                else -> return null
            }
        } else {
            if (value.count { it == ':' } > 1) return null
            val colon = value.lastIndexOf(':')
            rawHost = if (colon > 0) value.substring(0, colon) else value
            portText = if (colon > 0) value.substring(colon + 1) else null
        }

        val host = rawHost.trim()
        if (host.isBlank() || host.any { it.isWhitespace() } || '[' in host || ']' in host) return null
        val port = if (portText == null) defaultPort else portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null

        // A colon means this must be a valid IPv6 literal, not a malformed hostname.
        if (':' in host) {
            val address = runCatching { java.net.InetAddress.getByName(host) }.getOrNull()
            if (address !is java.net.Inet6Address) return null
        }
        return host to port
    }
}

/** Reads exactly [size] bytes; [java.io.InputStream.read] is allowed to return short. */
internal fun java.io.InputStream.readFully(buffer: ByteArray, size: Int = buffer.size): Boolean {
    var read = 0
    while (read < size) {
        val n = read(buffer, read, size - read)
        if (n <= 0) return false
        read += n
    }
    return true
}

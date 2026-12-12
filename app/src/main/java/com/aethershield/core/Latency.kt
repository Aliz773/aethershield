package com.aethershield.core

/**
 * What the Home screen can honestly say about latency.
 *
 * [Unknown] means nothing has been measured yet (no connection, or the user has not asked).
 * [Measuring] means a measurement is in flight right now.
 * [Timeout] means a measurement was attempted and did not come back in time -- that is
 * information, and different from "not measured".
 */
sealed interface LatencyState {
    data object Unknown : LatencyState
    data object Measuring : LatencyState
    data class Measured(val millis: Int) : LatencyState
    data object Timeout : LatencyState
}

/**
 * Latency through the tunnel, measured on demand.
 *
 * A TCP tunnel carries no ICMP, so a real "ping" is impossible and calling anything else one
 * would be a lie. What a user actually feels is how long a new connection takes to open, so
 * this measures exactly that: the SOCKS5 CONNECT handshake through Aether's own listener.
 * The targets are literal IPv4 addresses, so no DNS lookup happens outside the tunnel.
 *
 * Three samples are taken and the median is reported; that keeps one slow retransmission
 * from painting a healthy tunnel as terrible, and the three targets keep one blocked
 * address from turning every measurement into a timeout.
 */
object TunnelLatency {

    private val PROBE_TARGETS = listOf(
        "1.1.1.1" to 443,
        "1.0.0.1" to 443,
        "8.8.8.8" to 443,
    )
    private const val SAMPLES = 3
    private const val DEFAULT_SAMPLE_TIMEOUT_MS = 1_500

    fun measure(
        proxyHost: String,
        proxyPort: Int,
        timeoutMs: Int = DEFAULT_SAMPLE_TIMEOUT_MS,
    ): LatencyState {
        val samples = ArrayList<Int>(SAMPLES)
        repeat(SAMPLES) { index ->
            val (host, port) = PROBE_TARGETS[index % PROBE_TARGETS.size]
            SocksProbe.connectMillis(
                host = proxyHost,
                port = proxyPort,
                targetHost = host,
                targetPort = port,
                timeoutMs = timeoutMs,
            )?.let(samples::add)
        }
        if (samples.isEmpty()) return LatencyState.Timeout
        samples.sort()
        return LatencyState.Measured(samples[samples.size / 2].coerceAtLeast(1))
    }
}

package com.aethershield.vpn

import com.aethershield.core.ConnectionState
import com.aethershield.core.EngineEndpoint
import com.aethershield.core.EngineStatus
import com.aethershield.core.EngineUnavailableException
import com.aethershield.core.ExitFinder
import com.aethershield.core.ExitInfo
import com.aethershield.core.LatencyState
import com.aethershield.core.TunnelLatency
import com.aethershield.core.SocksExitFinder
import com.aethershield.core.SocksProbe
import com.aethershield.core.SmartPlan
import com.aethershield.core.TrafficMeter
import com.aethershield.core.TrafficSnapshot
import com.aethershield.core.TunnelEngine
import com.aethershield.core.TunnelHost
import com.aethershield.core.TunnelMode
import com.aethershield.core.VpnSettings
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The ONE authoritative connection lifecycle. Service, notification and UI all use this.
 *
 * "Connected" is published only after engine.start() AND the TUN are both up, and it is
 * withdrawn as soon as the core dies or stops answering. A dropped tunnel is retried with
 * backoff and reported as Reconnecting instead of leaving a stale "Connected" on screen.
 *
 * The same monitor loop that watches the tunnel also samples the forwarder's byte counters
 * ([traffic]) and, in a side coroutine, asks the exit what address it presents ([exitInfo]).
 *
 * Timings, the liveness probe and the exit lookup are injectable so the state machine can be
 * unit tested without a network or minutes of real time.
 */
class ConnectionManager(
    private val engine: TunnelEngine,
    private val timing: Timing = Timing(),
    private val probe: (EngineEndpoint) -> Boolean = DEFAULT_PROBE,
    private val exitFinder: ExitFinder = SocksExitFinder,
    /** Blocking latency measurement through the tunnel; injectable so tests stay offline. */
    private val latencyProbe: (EngineEndpoint) -> LatencyState = DEFAULT_LATENCY,
    /** Monotonic clock. Injected so the JVM tests do not need Android's SystemClock. */
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    data class Timing(
        /** How often the monitor wakes up; also the traffic sampling period. */
        val tickMs: Long = 500,
        /** How often the free "is the process still there" check runs. */
        val processCheckMs: Long = 2_000,
        /** How often a real CONNECT is pushed through the tunnel. Kept infrequent on purpose. */
        val probeIntervalMs: Long = 15_000,
        /** Consecutive failed probes before the tunnel counts as dead (~30 seconds). */
        val probeMisses: Int = 2,
        /** A failed probe is forgiven while real user traffic moved this recently. */
        val probeGraceMs: Long = 30_000,
        /** Session age that resets the retry budget. */
        val healthySessionMs: Long = 60_000,
        val maxAttempts: Int = 5,
        val baseBackoffMs: Long = 1_000,
        val maxBackoffMs: Long = 15_000,
        /** How often a known exit is re-checked, so a changed exit shows up on its own. */
        val exitRefreshMs: Long = 60_000,
        /** How often to retry when the exit could not be learned yet. */
        val exitRetryMs: Long = 15_000,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private val meter = TrafficMeter()

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val _exit = MutableStateFlow<ExitInfo?>(null)
    val exitInfo: StateFlow<ExitInfo?> = _exit.asStateFlow()

    /** Real latency through the tunnel: measured, in flight, timed out, or not asked yet. */
    private val _latency = MutableStateFlow<LatencyState>(LatencyState.Unknown)
    val latency: StateFlow<LatencyState> = _latency.asStateFlow()

    /**
     * One latency probe at a time: a second tap while the first is still running is ignored
     * instead of stacking sockets and then racing to publish the older answer.
     */
    private val latencyInFlight = AtomicBoolean(false)

    /**
     * Bumped by [resetLiveState] on every connect/disconnect. A probe captures it before it
     * starts and may only publish if it still matches, so a result that arrives after the
     * tunnel changed is discarded rather than shown for the wrong session.
     */
    @Volatile
    private var latencyGeneration = 0L

    /** The SOCKS5 port of the running tunnel; null when there is nothing to share. */
    private val _endpoint = MutableStateFlow<EngineEndpoint?>(null)
    val activeEndpoint: StateFlow<EngineEndpoint?> = _endpoint.asStateFlow()

    /** The protocol actually in use, which only differs from the setting under "Smart". */
    private val _activeMode = MutableStateFlow<TunnelMode?>(null)
    val activeMode: StateFlow<TunnelMode?> = _activeMode.asStateFlow()

    @Volatile
    private var session: Job? = null

    fun engineStatus(): EngineStatus = engine.status()

    fun clearLogs() = engine.clearLog()

    /**
     * Takes exactly one new latency measurement through the running tunnel. Only a tap while
     * Connected starts a probe; repeated taps during that probe return null and change
     * nothing. The returned Job is for tests -- the UI only cares about the [latency] flow.
     */
    fun refreshLatency(): Job? {
        val endpoint = _endpoint.value
        if (endpoint == null || _state.value !is ConnectionState.Connected) return null
        if (!latencyInFlight.compareAndSet(false, true)) return null
        val generation = latencyGeneration
        _latency.value = LatencyState.Measuring
        if (generation != latencyGeneration) {
            // The tunnel was reset between the checks above and the state change.
            latencyInFlight.set(false)
            _latency.value = LatencyState.Unknown
            return null
        }
        return scope.launch {
            try {
                val measured = withContext(Dispatchers.IO) {
                    runCatching { latencyProbe(endpoint) }.getOrElse { LatencyState.Timeout }
                }
                if (generation == latencyGeneration &&
                    _endpoint.value == endpoint &&
                    _state.value is ConnectionState.Connected
                ) {
                    _latency.value = measured
                }
            } finally {
                latencyInFlight.set(false)
            }
        }
    }

    /** The returned Job completes when the session has ended (Connected kept, or Error). */
    fun connect(settings: VpnSettings, host: TunnelHost): Job = scope.launch {
        val accepted = lock.withLock {
            val current = _state.value
            if (current is ConnectionState.Disconnected || current is ConnectionState.Error) {
                // Claimed under the same lock disconnect() takes, so it can never miss this job.
                session = currentCoroutineContext()[Job]
                _state.value = ConnectionState.Preparing
                true
            } else {
                false // rapid repeated presses end up here
            }
        }
        if (!accepted) return@launch
        runSession(settings, host)
    }

    fun disconnect(host: TunnelHost): Job = scope.launch {
        val accepted = lock.withLock {
            val current = _state.value
            if (current is ConnectionState.Disconnected || current is ConnectionState.Disconnecting) {
                false
            } else {
                _state.value = ConnectionState.Disconnecting
                true
            }
        }
        val running = session
        session = null
        if (accepted) running?.cancelAndJoin()
        host.detach()
        safeStop()
        resetLiveState()
        _state.value = ConnectionState.Disconnected
    }

    /**
     * Synchronous last resort for Service.onDestroy(), where the scope is already cancelled.
     * Resources are released and a stale "Connected" becomes Disconnected, but an Error is
     * deliberately kept: the service is stopped *because* of that error, and the user still
     * needs to read why the tunnel went away.
     */
    fun killNow() {
        session?.cancel()
        session = null
        engine.stopNow()
        resetLiveState()
        if (_state.value !is ConnectionState.Error) {
            _state.value = ConnectionState.Disconnected
        }
    }

    private suspend fun runSession(settings: VpnSettings, host: TunnelHost) {
        // Validate the choice as the user made it first: a Smart session that carries a
        // foreign handshake -- or any other option that needs a concrete protocol -- must be
        // rejected here rather than after Smart happens to resolve into MASQUE.
        settings.validate()?.let { problem ->
            fail(host, problem)
            return
        }
        // "Smart" has no flags of its own; validate the mode it would actually start with.
        val firstMode =
            if (settings.mode == TunnelMode.SMART) SmartPlan.modeFor(0) else settings.mode
        settings.copy(mode = firstMode).validate()?.let { problem ->
            fail(host, problem)
            return
        }

        var failures = 0
        var lastProblem = "the tunnel stopped answering"
        // Advanced only when a protocol fails to come up, so a reconnect after a drop keeps
        // the protocol that was working instead of walking the whole list again.
        var smartIndex = 0

        while (currentCoroutineContext().isActive) {
            val startedAt = clock()
            val mode =
                if (settings.mode == TunnelMode.SMART) SmartPlan.modeFor(smartIndex) else settings.mode
            val attempt = settings.copy(mode = mode)
            try {
                resetLiveState()
                _state.value =
                    if (failures == 0) ConnectionState.Connecting else ConnectionState.Reconnecting
                val endpoint = engine.start(attempt)
                host.attach(endpoint)
                // A greeting only proves the listener exists. This CONNECT proves the core can
                // actually carry traffic, so "Connected" is never published on a dead tunnel.
                if (!probe(endpoint)) {
                    throw EngineUnavailableException("the tunnel is up but does not carry traffic")
                }
                failures = 0
                _activeMode.value = mode
                _endpoint.value = endpoint
                _state.value = ConnectionState.Connected(clock())
                monitor(endpoint, host)
                lastProblem = "the tunnel stopped answering"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastProblem = e.message ?: e.javaClass.simpleName
                if (settings.mode == TunnelMode.SMART) smartIndex++
                safeStop()
                host.detach()
            }

            // A session that only just came up and died again is a failure; one that ran
            // for a while earns a fresh budget of attempts.
            if (clock() - startedAt >= timing.healthySessionMs) failures = 0
            failures++
            if (failures > timing.maxAttempts) {
                fail(host, lastProblem)
                return
            }
            resetLiveState()
            _state.value = ConnectionState.Reconnecting
            delay(backoffMs(failures))
        }
    }

    /**
     * Runs while the tunnel is up. The exit lookup is a side coroutine so a slow or blocked
     * lookup can never delay the liveness checks.
     */
    private suspend fun monitor(endpoint: EngineEndpoint, host: TunnelHost) = coroutineScope {
        // The lookup is cosmetic: whatever goes wrong in it, it may never take the tunnel
        // down with it, so its failures are contained here instead of reaching the session.
        val lookup = launch {
            try {
                pollExit(endpoint)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
        try {
            watchLoop(endpoint, host)
        } finally {
            lookup.cancel()
        }
    }

    /**
     * Publishes traffic every tick and returns as soon as the tunnel is no longer usable:
     * the process is gone, or a real CONNECT through the SOCKS5 proxy failed
     * [Timing.probeMisses] times in a row. Throws CancellationException when cancelled.
     */
    private suspend fun watchLoop(endpoint: EngineEndpoint, host: TunnelHost) {
        var misses = 0
        val startedAt = clock()
        var lastProbe = startedAt
        var lastProcessCheck = startedAt
        var lastTrafficAt = startedAt
        var lastUp = 0L
        var lastDown = 0L

        while (currentCoroutineContext().isActive) {
            delay(timing.tickMs)
            val now = clock()
            val snapshot = meter.sample(host.traffic(), now)
            _traffic.value = snapshot
            if (snapshot.upBytes != lastUp || snapshot.downBytes != lastDown) {
                lastUp = snapshot.upBytes
                lastDown = snapshot.downBytes
                lastTrafficAt = now
            }

            if (now - lastProcessCheck >= timing.processCheckMs) {
                lastProcessCheck = now
                if (!engine.isAlive) return
            }
            if (now - lastProbe >= timing.probeIntervalMs) {
                lastProbe = now
                if (probe(endpoint)) {
                    misses = 0
                } else if (now - lastTrafficAt < timing.probeGraceMs) {
                    // The probe target may be blocked while the tunnel still works for the
                    // user's own traffic, so do not tear down a tunnel that is demonstrably busy.
                    misses = 0
                } else if (++misses >= timing.probeMisses) {
                    return
                }
            }
        }
    }

    /** Keeps asking the exit what it is, until the tunnel goes away. */
    private suspend fun pollExit(endpoint: EngineEndpoint) {
        while (currentCoroutineContext().isActive) {
            val info = try {
                withContext(Dispatchers.IO) { exitFinder.find(endpoint.host, endpoint.port) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (info != null) _exit.value = info
            delay(if (info != null) timing.exitRefreshMs else timing.exitRetryMs)
        }
    }

    private fun fail(host: TunnelHost, message: String) {
        engine.stopNow()
        host.detach()
        resetLiveState()
        _state.value = ConnectionState.Error(message)
    }

    private fun resetLiveState() {
        // Invalidate any probe still in flight before clearing what it would publish to.
        latencyGeneration++
        meter.reset()
        _traffic.value = TrafficSnapshot()
        _exit.value = null
        _activeMode.value = null
        _endpoint.value = null
        _latency.value = LatencyState.Unknown
    }

    private suspend fun safeStop() {
        try {
            engine.stop()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun backoffMs(failures: Int): Long {
        val shift = (failures - 1).coerceIn(0, 4)
        return (timing.baseBackoffMs shl shift).coerceAtMost(timing.maxBackoffMs)
    }

    companion object {
        /**
         * A probe target must be a literal IPv4 so no DNS happens outside the tunnel. Three
         * independent HTTPS endpoints are tried in turn: relying on one address makes a
         * network that blocks that exact IP look like a dead tunnel.
         */
        private val PROBE_TARGETS = listOf(
            "1.1.1.1" to 443,
            "1.0.0.1" to 443,
            "8.8.8.8" to 443,
        )

        private val DEFAULT_LATENCY: (EngineEndpoint) -> LatencyState = { endpoint ->
            TunnelLatency.measure(proxyHost = endpoint.host, proxyPort = endpoint.port)
        }

        private val DEFAULT_PROBE: (EngineEndpoint) -> Boolean = { endpoint ->
            PROBE_TARGETS.any { (host, port) ->
                SocksProbe.connectsThrough(
                    host = endpoint.host,
                    port = endpoint.port,
                    targetHost = host,
                    targetPort = port,
                    timeoutMs = 3_000,
                )
            }
        }
    }
}

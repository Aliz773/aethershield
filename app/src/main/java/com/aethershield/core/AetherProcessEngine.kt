package com.aethershield.core

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/**
 * Runs the OFFICIAL prebuilt Aether v2.5.0 CLI binary as a child process
 * (shipped as jniLibs/arm64-v8a/libaether_cli.so so Android lets us exec it),
 * then waits until its local SOCKS5 proxy really answers.
 *
 * Verified against the binary's own embedded `--help`: the mode flags, `--h2/--h3`,
 * `--turbo`, `-4`, `--quick-reconnect`, `--bind`, `--native-lib-dir` and `--log-level`
 * all exist, and the SOCKS5 default is 127.0.0.1:1819. We never rely on that default: a port is picked for
 * us and passed with `--bind`, so a leftover process from a previous run can no longer
 * make the next start fail with a confusing "port already in use".
 */
class AetherProcessEngine(private val context: Context) : TunnelEngine {

    private val processLock = Any()
    private val logLock = Any()
    private val tail = ArrayDeque<LogEntry>()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var endpoint: EngineEndpoint? = null

    @Volatile
    private var pidMethod: java.lang.reflect.Method? = null

    /** Bumped for every process start; an old log pump must never write into a new session. */
    @Volatile
    private var generation = 0

    override val isAlive: Boolean
        get() = process?.isAlive == true

    override fun status(): EngineStatus {
        val p = process
        val log = synchronized(logLock) { tail.toList() }
        if (p == null || !p.isAlive) {
            val code = p?.let { runCatching { it.exitValue() }.getOrNull() }
            return EngineStatus(running = false, exitCode = code, lastLog = log)
        }
        return EngineStatus(
            running = true,
            pid = pidOf(p),
            endpoint = endpoint,
            lastLog = log,
        )
    }

    /**
     * `Process.pid()` is reflected on rather than called directly: it is present in the
     * platform but not resolvable at compile time here, and a missing pid must never be
     * able to break the build.
     */
    private fun pidOf(p: Process): Long? = runCatching {
        val m = pidMethod ?: Process::class.java.getMethod("pid").also { pidMethod = it }
        m.invoke(p) as? Long
    }.getOrNull()

    override suspend fun start(settings: VpnSettings): EngineEndpoint = withContext(Dispatchers.IO) {
        stopInternal(graceful = false)

        val exe = File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)
        if (!exe.exists()) {
            throw EngineUnavailableException(
                "libaether_cli.so not found in ${exe.parent} (wrong ABI, or packaging not extracted)"
            )
        }
        val psiphonBinary = resolvePsiphon(settings)

        // A free port is discovered by opening and immediately closing a loopback socket,
        // which leaves a tiny race before the core binds it. Retry with a fresh port if the
        // core reports that exact failure; never hide a real startup error behind a retry.
        var lastFailure: EngineUnavailableException? = null
        repeat(PORT_ATTEMPTS) {
            synchronized(logLock) { tail.clear() }

            // The main listener always keeps the WARP exit; a tor/psiphon layer opens a second
            // listener, and that second one is what the device has to be routed through.
            val port = freeLoopbackPort()
            val layered = settings.mode.layer != Layer.NONE
            val layerPort = if (layered) freeLoopbackPort(exclude = port) else 0
            val target = EngineEndpoint(AetherArgs.LOOPBACK, if (layered) layerPort else port)

            val args = AetherArgs.build(
                settings = settings,
                port = port,
                layerPort = layerPort,
                psiphonBinary = psiphonBinary,
                nativeLibDir = context.applicationInfo.nativeLibraryDir,
            )
            val builder = ProcessBuilder(listOf(exe.absolutePath) + args)
                .directory(context.filesDir)
                .redirectErrorStream(true)
            builder.environment()["HOME"] = context.filesDir.absolutePath
            // Zero Trust tokens never appear in argv; the CLI reads them from here.
            builder.environment().putAll(AetherArgs.environment(settings))

            val p = try {
                builder.start()
            } catch (e: IOException) {
                throw EngineUnavailableException("cannot start Aether: ${e.message}")
            }
            process = p
            endpoint = target
            pumpLogs(p, ++generation)

            // Bootstrapping tor -- or the Psiphon helper a foreign handshake needs -- is
            // measured in minutes on a filtered network, not seconds.
            val timeout = if (settings.mode.slowStart || settings.foreignHandshakeActive) {
                TOR_TIMEOUT_MS
            } else {
                START_TIMEOUT_MS
            }
            try {
                awaitReady(p, target, timeout)
                return@withContext target
            } catch (e: EngineUnavailableException) {
                lastFailure = e
                stopInternal(graceful = false)
                if (!isPortRace(e)) throw e
            }
        }
        throw lastFailure ?: EngineUnavailableException("Aether did not start")
    }

    /**
     * `psiphon-tunnel-core` is a separate Go executable shipped next to the Aether CLI in
     * `jniLibs/<abi>/libpsiphon-tunnel-core.so`. It is executed as a child process when a
     * Psiphon-layered mode is selected; the text below only fails when the file is missing
     * from this particular build.
     */
    private fun resolvePsiphon(settings: VpnSettings): String? {
        // A regional --handshake-via starts Psiphon for the handshake even in a plain MASQUE
        // mode, and the core's own search path does not include Android's lib directory.
        if (!settings.mode.needsPsiphonBinary && !settings.foreignHandshakeActive) return null
        val binary = File(context.applicationInfo.nativeLibraryDir, PSIPHON_BINARY)
        if (!binary.exists()) {
            throw EngineUnavailableException(
                "$PSIPHON_BINARY is missing from this build (looked in ${binary.parent})"
            )
        }
        return binary.absolutePath
    }

    override fun clearLog() {
        synchronized(logLock) { tail.clear() }
    }

    override suspend fun stop() = withContext(Dispatchers.IO) { stopInternal(graceful = true) }

    override fun stopNow() = stopInternal(graceful = false)

    private fun stopInternal(graceful: Boolean) {
        val p = synchronized(processLock) {
            val current = process
            process = null
            endpoint = null
            current
        } ?: return
        if (!p.isAlive) {
            runCatching { p.waitFor(1, TimeUnit.SECONDS) }
            return
        }
        p.destroy()
        try {
            // SIGTERM first so the core can flush aether.toml; force only if it hangs.
            val graceMs = if (graceful) 2_000L else 300L
            if (!p.waitFor(graceMs, TimeUnit.MILLISECONDS)) p.destroyForcibly()
        } catch (_: InterruptedException) {
            p.destroyForcibly()
            Thread.currentThread().interrupt()
        }
    }

    private suspend fun awaitReady(p: Process, target: EngineEndpoint, timeoutMs: Long) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            currentCoroutineContext().ensureActive()
            if (!p.isAlive) {
                val code = runCatching { p.exitValue() }.getOrNull()
                throw EngineUnavailableException("Aether exited (code $code): ${lastLines()}")
            }
            if (SocksProbe.greets(target.host, target.port, timeoutMs = 400)) return
            delay(400)
        }
        stopInternal(graceful = false)
        throw EngineUnavailableException(
            "Aether did not open SOCKS5 on ${target.port} within ${timeoutMs / 1000}s: ${lastLines()}"
        )
    }

    /** Keeps the last lines of the core's stdout so failures can explain themselves. */
    private fun pumpLogs(p: Process, myGeneration: Int) {
        Thread({
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    Log.d(TAG, line)
                    synchronized(logLock) {
                        // The process was replaced while this thread was still draining its
                        // stream; those lines belong to the previous session.
                        if (myGeneration != generation) return@synchronized
                        tail.addLast(LogEntry(System.currentTimeMillis(), line))
                        while (tail.size > TAIL_LINES) tail.removeFirst()
                    }
                }
            } catch (_: IOException) {
                // process ended
            }
        }, "aether-log").apply { isDaemon = true }.start()
    }

    /** The core was killed between our port probe and its own bind: retry with another port. */
    private fun isPortRace(e: EngineUnavailableException): Boolean {
        val message = e.message?.lowercase().orEmpty()
        return "address already in use" in message ||
            "eaddrinuse" in message ||
            ("bind" in message && "in use" in message)
    }

    private fun freeLoopbackPort(exclude: Int? = null): Int {
        val address = InetAddress.getByName(AetherArgs.LOOPBACK)
        repeat(8) {
            val candidate = ServerSocket(0, 1, address).use { it.localPort }
            if (candidate != exclude) return candidate
        }
        throw EngineUnavailableException("could not reserve two distinct loopback ports")
    }

    private fun lastLines(): String =
        synchronized(logLock) { tail.takeLast(5).joinToString(" | ") { it.text } }.ifBlank { "(no output)" }

    companion object {
        /** Must match the binaries in jniLibs/arm64-v8a/. */
        const val BINARY_NAME = "libaether_cli.so"
        const val PSIPHON_BINARY = "libpsiphon-tunnel-core.so"
        const val CORE_VERSION = "2.5.0"

        private const val TAG = "AetherCore"
        private const val START_TIMEOUT_MS = 90_000L
        private const val TOR_TIMEOUT_MS = 240_000L
        private const val TAIL_LINES = 40
        private const val PORT_ATTEMPTS = 3
    }
}

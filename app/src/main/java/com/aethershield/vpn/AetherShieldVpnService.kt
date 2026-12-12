package com.aethershield.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aethershield.AppContainer
import com.aethershield.R
import com.aethershield.core.ConnectionState
import com.aethershield.core.EngineEndpoint
import com.aethershield.core.EngineUnavailableException
import com.aethershield.core.HevForwarder
import com.aethershield.core.TunCounters
import com.aethershield.core.TunnelHost
import com.aethershield.core.labelRes
import com.aethershield.ui.MainActivity
import com.aethershield.widget.VpnWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object VpnController {
    /** Non-null => the system consent dialog must be shown first. */
    fun consentIntent(ctx: Context): Intent? = VpnService.prepare(ctx)

    fun start(ctx: Context) {
        ContextCompat.startForegroundService(ctx, Intent(ctx, AetherShieldVpnService::class.java))
    }

    fun stop(ctx: Context) {
        ctx.startService(
            Intent(ctx, AetherShieldVpnService::class.java).setAction(AetherShieldVpnService.ACTION_DISCONNECT)
        )
    }

    /** Rebuilds the TUN with the current system-bypass list, then connects again. */
    fun reconnect(ctx: Context) {
        ContextCompat.startForegroundService(
            ctx,
            Intent(ctx, AetherShieldVpnService::class.java).setAction(AetherShieldVpnService.ACTION_RECONNECT),
        )
    }
}

class AetherShieldVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var tun: ParcelFileDescriptor? = null
    private var alive = true

    /**
     * The TUN is kept while the core reconnects with a new SOCKS port; hev-socks5-tunnel keeps a
     * foreign fd instead of closing it. It is rebuilt only when the per-app allow/deny list must
     * change (ACTION_RECONNECT), because Android applies that list in Builder.establish().
     */
    private inner class Host : TunnelHost {
        /**
         * Read when the TUN is first established. Changing the list needs a reconnect because
         * Android applies allow/deny lists in Builder.establish(), not to a live interface.
         */
        @Volatile
        var bypassPackages: Set<String> = emptySet()

        override suspend fun attach(endpoint: EngineEndpoint) = withContext(Dispatchers.IO) {
            val pfd = tun ?: openTun().also { tun = it }
            AppContainer.forwarder.start(pfd, endpoint)
        }

        override fun detach() {
            runCatching { AppContainer.forwarder.stop() }
            runCatching { tun?.close() }
            tun = null
        }

        override fun traffic(): TunCounters? = AppContainer.forwarder.traffic()

        private fun openTun(): ParcelFileDescriptor {
            val builder = Builder()
                .setSession("AetherShield")
                .setMtu(HevForwarder.TUN_MTU)
                .addAddress(TUN_ADDRESS, 32)
                // Dual stack, not IPv4-only: without this, every IPv6 packet (and on many mobile
                // networks that is most traffic) bypasses the tunnel and leaks the user's address.
                .addAddress(TUN_ADDRESS_V6, 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("1.0.0.1")
                .addDnsServer(TUN_DNS_V6_1)
                .addDnsServer(TUN_DNS_V6_2)
                // Keeps the core's own sockets (and our probes) out of the tunnel: no loop.
                .addDisallowedApplication(packageName)

            // Per-app split tunneling. A package can disappear between selection and connect;
            // skipping it is better than failing the whole VPN, so each add is guarded.
            BypassPolicy.packages(bypassPackages, packageName).forEach { pkg ->
                runCatching { builder.addDisallowedApplication(pkg) }
            }

            return builder.establish() ?: throw EngineUnavailableException(
                "VPN permission is missing or was revoked"
            )
        }
    }

    private val host = Host()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        scope.launch {
            AppContainer.connection.state.collect { s ->
                // Sharing without a tunnel is a door with nothing behind it. Turn it off as
                // soon as the VPN leaves Connected, even if the user is on another screen.
                if (s !is ConnectionState.Connected) runCatching { AppContainer.sharing.stop() }
                if (alive) runCatching {
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIF_ID, buildNotification(s))
                    VpnWidgetProvider.refresh(this@AetherShieldVpnService)
                }
            }
        }
        scope.launch {
            // The ongoing notification is the persistent indicator that sharing is on. Refresh
            // it when the listener starts or stops, not on every one-second byte-count update.
            var wasRunning: Boolean? = null
            AppContainer.sharing.state.collect { sharing ->
                if (sharing.running != wasRunning) {
                    wasRunning = sharing.running
                    if (alive) runCatching {
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIF_ID, buildNotification(AppContainer.connection.state.value))
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification(AppContainer.connection.state.value))
        val manager = AppContainer.connection
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                val job = manager.disconnect(host)
                scope.launch { job.join(); shutdown() }
            }

            ACTION_RECONNECT -> scope.launch {
                // disconnect() closes the TUN, so the next attach() builds it from the fresh
                // bypass list. This is the only way Android can change a live VpnService's
                // per-app allow/deny lists.
                manager.disconnect(host).join()
                connectSaved()
            }

            else -> scope.launch { connectSaved() }
        }
        return START_NOT_STICKY
    }

    private suspend fun connectSaved() {
        val settings = AppContainer.settings.settings.first()
        // The TUN is built during connect(), so the newest list is captured first.
        host.bypassPackages = AppContainer.settings.bypassPackages.first()
        // Returns only when the session is over: Connected (kept), or Error.
        AppContainer.connection.connect(settings, host).join()
        if (AppContainer.connection.state.value is ConnectionState.Error) shutdown()
    }

    private fun shutdown() {
        alive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        AppContainer.connection.disconnect(host)
        super.onRevoke()
    }

    override fun onDestroy() {
        alive = false
        scope.cancel()
        // The scope is gone, so the suspending teardown cannot run: take the core down here.
        runCatching { AppContainer.sharing.stop() }
        runCatching { AppContainer.connection.killNow() }
        host.detach()
        super.onDestroy()
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    private fun buildNotification(state: ConnectionState): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val disconnect = PendingIntent.getService(
            this, 1,
            Intent(this, AetherShieldVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE,
        )

        val accent = when (state) {
            is ConnectionState.Connected -> 0xFF00C8F0.toInt()
            is ConnectionState.Error -> 0xFFFF453A.toInt()
            else -> 0xFFF5F7FA.toInt()
        }
        val sharing = AppContainer.sharing.state.value
        val statusText = if (sharing.running && state is ConnectionState.Connected) {
            getString(
                R.string.notif_sharing,
                sharing.bindAddress ?: "—",
                sharing.httpPort,
            )
        } else {
            getString(state.labelRes())
        }
        val card = RemoteViews(packageName, R.layout.notification_vpn).apply {
            setTextViewText(R.id.notif_status, statusText)
            setTextColor(R.id.notif_status, accent)
            val since = (state as? ConnectionState.Connected)?.sinceElapsedRealtime
            if (since != null) {
                setChronometer(R.id.notif_timer, since, null, true)
                setViewVisibility(R.id.notif_timer, View.VISIBLE)
            } else {
                setViewVisibility(R.id.notif_timer, View.GONE)
            }
        }

        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setLargeIcon(BitmapFactory.decodeResource(resources, R.drawable.notif_large))
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(card)
            .setCustomBigContentView(card)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setContentIntent(open)
            .addAction(0, getString(R.string.btn_disconnect), disconnect)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val ACTION_DISCONNECT = "com.aethershield.DISCONNECT"
        const val ACTION_RECONNECT = "com.aethershield.RECONNECT"
        private const val CHANNEL = "vpn_status"
        private const val NOTIF_ID = 1
        private const val TUN_ADDRESS = "10.8.0.2"
        private const val TUN_ADDRESS_V6 = "fc00::2"
        private const val TUN_DNS_V6_1 = "2606:4700:4700::1111"
        private const val TUN_DNS_V6_2 = "2606:4700:4700::1001"
    }
}

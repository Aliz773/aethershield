package com.aethershield

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import com.aethershield.core.AetherProcessEngine
import com.aethershield.core.HevForwarder
import com.aethershield.core.TunForwarder
import com.aethershield.data.SettingsRepository
import com.aethershield.sharing.SharingServer
import com.aethershield.vpn.ConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Manual DI (no Hilt yet, to keep the first build simple). Swap to Hilt later. */
object AppContainer {
    // Only the application context is stored (init() calls applicationContext). That context
    // lives as long as the process, so this is not an Activity leak.
    @SuppressLint("StaticFieldLeak")
    lateinit var settings: SettingsRepository
        private set
    lateinit var connection: ConnectionManager
        private set
    lateinit var forwarder: TunForwarder
        private set
    lateinit var sharing: SharingServer
        private set

    /** Process-lifetime work that must not die with an Activity. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(context: Context) {
        val app = context.applicationContext
        settings = SettingsRepository(app)
        forwarder = HevForwarder(app)
        connection = ConnectionManager(AetherProcessEngine(app))
        // The share server reads the tunnel's current SOCKS port on every connection, so it
        // survives a reconnect without being restarted.
        sharing = SharingServer(upstream = { connection.activeEndpoint.value })
        // First install only; an upgrade is detected inside the repository and is never seeded
        // over the user's existing choices.
        appScope.launch { settings.seedInitialDefaults() }
    }
}

class AetherShieldApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppContainer.init(this)
        // Android decides when this actually runs; it is a daily-ish check, not a guarantee.
        com.aethershield.update.UpdateScheduler.schedule(this)
    }
}

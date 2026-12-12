package com.aethershield.qs

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aethershield.AppContainer
import com.aethershield.R
import com.aethershield.core.ConnectionState
import com.aethershield.core.labelRes
import com.aethershield.ui.MainActivity
import com.aethershield.vpn.VpnController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Quick Settings tile: the same toggle as the app, with the settings the user already saved.
 * The tile only reflects state while it is being listened to, which is all Android guarantees.
 */
class VpnTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watchJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        render()
        watchJob?.cancel()
        watchJob = scope.launch {
            AppContainer.connection.state.collect { render() }
        }
    }

    override fun onStopListening() {
        watchJob?.cancel()
        watchJob = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        when (AppContainer.connection.state.value) {
            is ConnectionState.Connected,
            is ConnectionState.Connecting,
            is ConnectionState.Reconnecting,
            is ConnectionState.Preparing,
            -> VpnController.stop(this)

            // Already stopping: another tap must not be treated as "start".
            ConnectionState.Disconnecting -> Unit

            else -> {
                if (VpnController.consentIntent(this) != null) {
                    // Consent can only be granted from an Activity.
                    unlockAndRun { openApp() }
                } else {
                    VpnController.start(this)
                }
            }
        }
        render()
    }

    // Newer Android replaced this overload with one taking a PendingIntent. The old call is
    // still the only one available below API 34, guarded by the SDK check below.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            startActivityAndCollapse(intent)
        }
    }

    private fun render() {
        val tile = qsTile ?: return
        val state = AppContainer.connection.state.value
        tile.state = when (state) {
            is ConnectionState.Connected,
            is ConnectionState.Connecting,
            is ConnectionState.Reconnecting,
            is ConnectionState.Preparing,
            -> Tile.STATE_ACTIVE

            // The system greys the tile out, so nobody can ask for "start" mid-stop.
            ConnectionState.Disconnecting -> Tile.STATE_UNAVAILABLE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = getString(R.string.app_name)
        tile.subtitle = getString(state.labelRes())
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_vpn)
        tile.updateTile()
    }
}

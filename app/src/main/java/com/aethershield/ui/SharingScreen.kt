package com.aethershield.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aethershield.AppContainer
import com.aethershield.R
import com.aethershield.core.ConnectionState
import com.aethershield.data.SettingsRepository
import com.aethershield.sharing.ClientOs
import com.aethershield.sharing.NetworkAddresses
import com.aethershield.sharing.SharedClient
import com.aethershield.sharing.SharingServer
import com.aethershield.sharing.SharingState
import com.aethershield.ui.components.AetherCard
import com.aethershield.ui.components.AetherSectionHeader
import com.aethershield.ui.components.AetherTopBar
import com.aethershield.ui.components.GlyphCopy
import com.aethershield.ui.theme.AetherText
import com.aethershield.ui.theme.Palette
import com.aethershield.ui.theme.Space
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SharingViewModel(
    private val server: SharingServer,
    private val settings: SettingsRepository,
) : ViewModel() {
    /** The server owns the state; the screen observes it instead of polling a snapshot. */
    val state: StateFlow<SharingState> = server.state

    /**
     * Only the SOCKS5 listener asks for a password. HTTP stays open because Android's
     * whole-device Wi-Fi proxy can send only a host and port.
     */
    val socksPasswordRequired: StateFlow<Boolean> = settings.sharingPasswordRequired
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Applies immediately even before DataStore's next emission reaches the screen. */
    private var passwordOverride: Boolean? = null

    fun setEnabled(enabled: Boolean) {
        if (enabled) {
            // A blank address is refused by the server and shown as an error, never turned
            // into an accidental 0.0.0.0 listener.
            server.start(
                NetworkAddresses.primary()?.ip.orEmpty(),
                requireSocksAuth = passwordOverride ?: socksPasswordRequired.value,
            )
        } else {
            server.stop()
        }
    }

    fun setSocksPasswordRequired(required: Boolean) {
        passwordOverride = required
        // Apply to the live listener first: the server reads this per handshake and never
        // restarts the HTTP listener, so a slow disk write cannot delay the switch.
        server.setSocksAuth(required)
        viewModelScope.launch { settings.setSharingPasswordRequired(required) }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                SharingViewModel(AppContainer.sharing, AppContainer.settings)
            }
        }
    }
}

private fun ClientOs.emoji(): String = when (this) {
    ClientOs.ANDROID -> "🤖"
    ClientOs.IOS -> "🍎"
    ClientOs.WINDOWS -> "🪟"
    ClientOs.MACOS -> "🍏"
    ClientOs.LINUX -> "🐧"
    ClientOs.UNKNOWN -> "❓"
}

private fun ClientOs.label(): String = when (this) {
    ClientOs.ANDROID -> "Android"
    ClientOs.IOS -> "iOS"
    ClientOs.WINDOWS -> "Windows"
    ClientOs.MACOS -> "macOS"
    ClientOs.LINUX -> "Linux"
    ClientOs.UNKNOWN -> "Unknown device"
}

@Suppress("DEPRECATION")
@Composable
fun SharingScreen(
    onBack: () -> Unit,
    vm: SharingViewModel = viewModel(factory = SharingViewModel.Factory),
) {
    val sharing by vm.state.collectAsState()
    val socksPasswordRequired by vm.socksPasswordRequired.collectAsState()
    val connection by AppContainer.connection.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val connected = connection is ConnectionState.Connected

    // The service stops sharing when the tunnel drops; this also covers the moment before the
    // service observer runs, so the switch never lies about an open listener.
    LaunchedEffect(connected) {
        if (!connected && sharing.running) vm.setEnabled(false)
    }

    val addresses by produceState(initialValue = NetworkAddresses.ipv4()) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = NetworkAddresses.ipv4()
                delay(3_000)
            }
        }
    }
    val primaryIp = sharing.bindAddress ?: addresses.firstOrNull()?.ip ?: "\u2014"
    val http = "$primaryIp:${sharing.httpPort}"
    val socks = "$primaryIp:${sharing.socksPort}"
    val socksAuthOn = if (sharing.running) sharing.socksAuth else socksPasswordRequired

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.screen)
            .padding(top = 12.dp, bottom = Space.section),
        verticalArrangement = Arrangement.spacedBy(Space.standard),
    ) {
        AetherTopBar(
            title = stringResource(R.string.nav_sharing),
            subtitle = stringResource(R.string.share_subtitle),
            back = { AetherBackButton(onBack) },
        )

        AetherCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.share_enable), style = AetherText.cardTitle, color = scheme.onSurface)
                    Text(
                        stringResource(if (sharing.running) R.string.share_running else R.string.share_stopped),
                        style = AetherText.label,
                        color = if (sharing.running) Palette.Green else scheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = sharing.running,
                    enabled = connected,
                    onCheckedChange = vm::setEnabled,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.share_password_toggle),
                        style = AetherText.body,
                        color = scheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(R.string.share_password_hint),
                        style = AetherText.label,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = socksAuthOn,
                    onCheckedChange = vm::setSocksPasswordRequired,
                )
            }
            if (!connected) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.share_needs_vpn), style = AetherText.label, color = scheme.error)
            }
            sharing.error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = AetherText.label, color = scheme.error)
            }
        }

        val token = sharing.token
        if (sharing.running && sharing.socksAuth && token != null) {
            TokenCard(
                token = token,
                onCopy = { clipboard.setText(AnnotatedString(token)) },
            )
        }
        if (sharing.running) {
            AetherCard {
                Text(
                    stringResource(R.string.share_open_warning),
                    style = AetherText.label,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        ProxyCard(
            title = stringResource(R.string.share_http_proxy),
            address = http,
            enabled = sharing.running,
            onCopy = { clipboard.setText(AnnotatedString(http)) },
        )
        ProxyCard(
            title = stringResource(R.string.share_socks_proxy),
            address = socks,
            enabled = sharing.running,
            onCopy = { clipboard.setText(AnnotatedString(socks)) },
        )

        Text(
            stringResource(if (socksAuthOn) R.string.share_setup else R.string.share_setup_open),
            style = AetherText.label,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        if (addresses.size > 1) {
            AetherCard {
                Text(
                    stringResource(R.string.share_other_addresses),
                    style = AetherText.label,
                    color = scheme.onSurfaceVariant,
                )
                addresses.drop(1).forEach { address ->
                    Text(
                        "${address.ip}  ·  ${address.interfaceName}",
                        style = AetherText.label.copy(fontFamily = FontFamily.Monospace),
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        AetherSectionHeader(stringResource(R.string.share_clients))
        AetherCard {
            if (sharing.clients.isEmpty()) {
                Text(
                    stringResource(R.string.share_no_clients),
                    style = AetherText.body,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                sharing.clients.forEach { ClientRow(it) }
            }
        }
    }
}

@Composable
private fun TokenCard(token: String, onCopy: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val copyDescription = stringResource(R.string.cd_copy)
    AetherCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.share_token),
                    style = AetherText.label,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    token,
                    style = AetherText.value.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 24.sp,
                        letterSpacing = 3.sp,
                    ),
                    color = scheme.primary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.share_token_hint),
                    style = AetherText.label,
                    color = scheme.onSurfaceVariant,
                )
            }
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(scheme.surfaceContainerHigh)
                    .semantics { contentDescription = copyDescription }
                    .clickable(role = Role.Button, onClick = onCopy),
                contentAlignment = Alignment.Center,
            ) {
                GlyphCopy(tint = scheme.primary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ProxyCard(title: String, address: String, enabled: Boolean, onCopy: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val copyDescription = stringResource(R.string.cd_copy)
    AetherCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = AetherText.label, color = scheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text(
                    address,
                    style = AetherText.value.copy(fontFamily = FontFamily.Monospace, fontSize = 17.sp),
                    color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant,
                )
            }
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(scheme.surfaceContainerHigh)
                    .semantics { contentDescription = copyDescription }
                    .clickable(role = Role.Button, onClick = onCopy),
                contentAlignment = Alignment.Center,
            ) {
                GlyphCopy(tint = scheme.primary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ClientRow(client: SharedClient) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(client.os.emoji(), fontSize = 18.sp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${client.deviceName ?: client.os.label()} · ${client.address}",
                style = AetherText.body,
                color = scheme.onSurface,
            )
            Text(
                "${client.protocol} · ↓ ${formatBytes(client.downBytes)} · ↑ ${formatBytes(client.upBytes)}",
                style = AetherText.label,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

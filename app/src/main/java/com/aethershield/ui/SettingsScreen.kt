package com.aethershield.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aethershield.AppContainer
import com.aethershield.R
import com.aethershield.core.IpVersion
import com.aethershield.core.MasqueSni
import com.aethershield.core.Nat64Setting
import com.aethershield.core.PsiphonCountries
import com.aethershield.core.NoizeProfile
import com.aethershield.core.ScanMode
import com.aethershield.core.ThemeMode
import com.aethershield.core.Transport
import com.aethershield.core.TunnelMode
import com.aethershield.core.VpnSettings
import com.aethershield.core.ZeroTrustAuth
import com.aethershield.core.ZeroTrustSettings
import com.aethershield.core.hasSelectableCountry
import com.aethershield.core.isGool
import com.aethershield.core.isIdle
import com.aethershield.core.mayUseMasque
import com.aethershield.data.SettingsRepository
import com.aethershield.ui.components.AetherCard
import com.aethershield.ui.components.AetherChevron
import com.aethershield.ui.components.AetherSectionHeader
import com.aethershield.ui.components.AetherSettingRow
import com.aethershield.ui.components.AetherTopBar
import com.aethershield.ui.theme.AetherText
import com.aethershield.ui.theme.Space
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(private val repo: SettingsRepository) : ViewModel() {
    val settings: StateFlow<VpnSettings> =
        repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, VpnSettings())
    val themeMode: StateFlow<ThemeMode> =
        repo.themeMode.stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.SYSTEM)
    val bypassPackages: StateFlow<Set<String>> =
        repo.bypassPackages.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    fun setTheme(v: ThemeMode) { viewModelScope.launch { repo.setTheme(v) } }
    fun setMode(v: TunnelMode) { viewModelScope.launch { repo.setMode(v) } }
    fun setTransport(v: Transport) { viewModelScope.launch { repo.setTransport(v) } }
    fun setScan(v: ScanMode) { viewModelScope.launch { repo.setScan(v) } }
    fun setNoize(v: NoizeProfile) { viewModelScope.launch { repo.setNoize(v) } }
    fun setIp(v: IpVersion) { viewModelScope.launch { repo.setIpVersion(v) } }
    fun setRegion(v: String?) { viewModelScope.launch { repo.setPsiphonRegion(v) } }
    fun setHandshake(v: String?) { viewModelScope.launch { repo.setHandshakeVia(v) } }
    fun setNat64(v: Nat64Setting) { viewModelScope.launch { repo.setNat64(v) } }
    fun setMasqueSni(v: String?) { viewModelScope.launch { repo.setMasqueSni(v) } }
    fun setZeroTrust(v: ZeroTrustSettings) { viewModelScope.launch { repo.setZeroTrust(v) } }

    companion object {
        val Factory = viewModelFactory { initializer { SettingsViewModel(AppContainer.settings) } }
    }
}

@Composable
fun SettingsScreen(
    onOpenSharing: () -> Unit,
    onOpenBypass: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenAbout: () -> Unit,
    vm: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory),
) {
    val settings by vm.settings.collectAsState()
    val theme by vm.themeMode.collectAsState()
    val bypass by vm.bypassPackages.collectAsState()
    val state by AppContainer.connection.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val locked = !state.isIdle

    var dialog by remember { mutableStateOf("") }
    var country by remember { mutableStateOf(false) }
    var handshakeCountry by remember { mutableStateOf(false) }
    var nat64Dialog by remember { mutableStateOf(false) }
    var sniDialog by remember { mutableStateOf(false) }
    var zeroTrustDialog by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.screen)
            .padding(top = 12.dp, bottom = Space.section),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AetherTopBar(
            title = stringResource(R.string.nav_settings),
            subtitle = stringResource(R.string.settings_subtitle),
        )

        if (locked) {
            Text(
                stringResource(R.string.cfg_locked),
                style = AetherText.label,
                color = scheme.error,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp),
            )
        }

        AetherSectionHeader(stringResource(R.string.settings_appearance))
        AetherCard(contentPadding = 0.dp) {
            AetherSettingRow(
                title = stringResource(R.string.settings_theme),
                description = stringResource(theme.labelRes()),
                onClick = { dialog = "theme" },
            )
        }

        AetherSectionHeader(stringResource(R.string.settings_connection))
        AetherCard(contentPadding = 0.dp) {
            AetherSettingRow(
                title = stringResource(R.string.cfg_mode),
                description = stringResource(settings.mode.labelRes()),
                onClick = { if (!locked) dialog = "mode" },
            )
            AetherSettingRow(
                title = stringResource(R.string.cfg_transport),
                description = if (settings.mode.mayUseMasque) {
                    stringResource(settings.transport.labelRes())
                } else {
                    stringResource(R.string.cfg_transport_na)
                },
                onClick = { if (!locked && settings.mode.mayUseMasque) dialog = "transport" },
            )
            AetherSettingRow(
                title = stringResource(R.string.settings_ip),
                description = stringResource(settings.ip.labelRes()),
                onClick = { if (!locked) dialog = "ip" },
            )
            if (settings.mode.hasSelectableCountry) {
                AetherSettingRow(
                    title = stringResource(R.string.exit_country_title),
                    description = settings.psiphonRegion?.let { countryLabel(it) }
                        ?: stringResource(R.string.country_auto),
                    onClick = { if (!locked) country = true },
                )
            }
            // A stored handshake is shown even in a mode that no longer applies it, so the
            // user always has a way to clear it; otherwise switching to WireGuard would
            // strand the option with no visible control.
            if (settings.mode.mayUseMasque || settings.handshakeVia != null) {
                val via = settings.handshakeVia
                val handshakeDescription = when {
                    via == null && !settings.mode.usesMasque ->
                        stringResource(R.string.settings_foreign_handshake_pick_mode)
                    via != null && !settings.mode.usesMasque ->
                        stringResource(R.string.settings_foreign_handshake_saved_needs_mode, countryLabel(via))
                    via != null && settings.transport != Transport.HTTP3_QUIC ->
                        stringResource(R.string.settings_foreign_handshake_saved_needs_h3, countryLabel(via))
                    via != null && settings.ip == IpVersion.IPV6 ->
                        stringResource(R.string.settings_foreign_handshake_saved_needs_v4, countryLabel(via))
                    via != null ->
                        stringResource(R.string.settings_foreign_handshake_desc, countryLabel(via))
                    settings.transport != Transport.HTTP3_QUIC ->
                        stringResource(R.string.settings_foreign_handshake_needs_h3)
                    settings.ip == IpVersion.IPV6 ->
                        stringResource(R.string.settings_foreign_handshake_needs_v4)
                    else -> stringResource(R.string.settings_foreign_handshake_off)
                }
                val canChange = settings.canUseForeignHandshake || via != null
                AetherSettingRow(
                    title = stringResource(R.string.settings_foreign_handshake),
                    description = handshakeDescription,
                    onClick = { if (!locked && canChange) handshakeCountry = true },
                    trailing = if (canChange) {
                        { AetherChevron() }
                    } else {
                        {}
                    },
                )
            }
            if (settings.mode.isGool) {
                AetherSettingRow(
                    title = stringResource(R.string.settings_nat64),
                    description = settings.nat64.countryCode?.let { countryLabel(it) }
                        ?: stringResource(R.string.nat64_auto),
                    onClick = { if (!locked) nat64Dialog = true },
                )
            }
        }

        AetherSectionHeader(stringResource(R.string.settings_advanced))
        AetherCard(contentPadding = 0.dp) {
            AetherSettingRow(
                title = stringResource(R.string.settings_scan),
                description = stringResource(settings.scan.labelRes()),
                onClick = { if (!locked) dialog = "scan" },
            )
            AetherSettingRow(
                title = stringResource(R.string.settings_noize),
                description = stringResource(settings.noize.labelRes()),
                onClick = { if (!locked) dialog = "noize" },
            )
            if (settings.mode.mayUseMasque) {
                AetherSettingRow(
                    title = stringResource(R.string.settings_masque_sni),
                    description = settings.masqueSni ?: stringResource(R.string.settings_masque_sni_auto),
                    onClick = { if (!locked) sniDialog = true },
                )
            }
            if (settings.mode.isTunnel || settings.mode == TunnelMode.SMART) {
                AetherSettingRow(
                    title = stringResource(R.string.settings_zero_trust),
                    description = settings.zeroTrust.normalizedTeam?.let {
                        stringResource(R.string.settings_zero_trust_team, it)
                    } ?: stringResource(R.string.settings_zero_trust_off),
                    onClick = { if (!locked) zeroTrustDialog = true },
                )
            }
            AetherSettingRow(
                title = stringResource(R.string.settings_bypass),
                description = if (bypass.isEmpty()) {
                    stringResource(R.string.bypass_off)
                } else {
                    pluralStringResource(R.plurals.bypass_count, bypass.size, bypass.size)
                },
                onClick = onOpenBypass,
            )
        }

        AetherSectionHeader(stringResource(R.string.settings_more))
        AetherCard(contentPadding = 0.dp) {
            AetherSettingRow(
                title = stringResource(R.string.nav_sharing),
                description = stringResource(R.string.share_subtitle),
                onClick = onOpenSharing,
            )
            AetherSettingRow(
                title = stringResource(R.string.settings_diagnostics),
                description = stringResource(R.string.logs_hint),
                onClick = onOpenLogs,
            )
            AetherSettingRow(
                title = stringResource(R.string.nav_about),
                description = stringResource(R.string.about_tagline),
                onClick = onOpenAbout,
            )
        }

        Text(
            stringResource(R.string.settings_version_footer),
            style = AetherText.label,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
    }

    when (dialog) {
        "theme" -> ChoiceDialog(
            title = stringResource(R.string.settings_theme),
            options = ThemeMode.entries,
            selected = theme,
            label = { stringResource(it.labelRes()) },
            onDismiss = { dialog = "" },
            onSelect = { vm.setTheme(it); dialog = "" },
        )
        "mode" -> ChoiceDialog(
            title = stringResource(R.string.cfg_mode),
            options = TunnelMode.entries,
            selected = settings.mode,
            label = { stringResource(it.labelRes()) },
            onDismiss = { dialog = "" },
            onSelect = { vm.setMode(it); dialog = "" },
        )
        "transport" -> ChoiceDialog(
            title = stringResource(R.string.cfg_transport),
            options = Transport.entries,
            selected = settings.transport,
            label = { stringResource(it.labelRes()) },
            onDismiss = { dialog = "" },
            onSelect = { vm.setTransport(it); dialog = "" },
        )
        "ip" -> ChoiceDialog(
            title = stringResource(R.string.settings_ip),
            options = IpVersion.entries,
            selected = settings.ip,
            label = { stringResource(it.labelRes()) },
            onDismiss = { dialog = "" },
            onSelect = { vm.setIp(it); dialog = "" },
        )
        "scan" -> ChoiceDialog(
            title = stringResource(R.string.settings_scan),
            options = ScanMode.entries,
            selected = settings.scan,
            label = { stringResource(it.labelRes()) },
            onDismiss = { dialog = "" },
            onSelect = { vm.setScan(it); dialog = "" },
        )
        "noize" -> ChoiceDialog(
            title = stringResource(R.string.settings_noize),
            options = NoizeProfile.entries,
            selected = settings.noize,
            label = { stringResource(it.labelRes()) },
            onDismiss = { dialog = "" },
            onSelect = { vm.setNoize(it); dialog = "" },
        )
    }

    if (country) {
        CountryPickerDialog(
            selected = settings.psiphonRegion,
            onDismiss = { country = false },
            onPick = { vm.setRegion(it); country = false },
            onClear = { vm.setRegion(null); country = false },
            allowedCodes = PsiphonCountries.codes,
        )
    }

    if (handshakeCountry) {
        CountryPickerDialog(
            selected = settings.handshakeVia,
            onDismiss = { handshakeCountry = false },
            onPick = { vm.setHandshake(it); handshakeCountry = false },
            onClear = { vm.setHandshake(null); handshakeCountry = false },
            allowedCodes = PsiphonCountries.codes,
        )
    }

    if (nat64Dialog) {
        ChoiceDialog(
            title = stringResource(R.string.settings_nat64),
            options = Nat64Setting.entries,
            selected = settings.nat64,
            label = { value ->
                value.countryCode?.let { countryLabel(it) }
                    ?: stringResource(R.string.nat64_auto)
            },
            onDismiss = { nat64Dialog = false },
            onSelect = { vm.setNat64(it); nat64Dialog = false },
        )
    }

    if (sniDialog) {
        SniDialog(
            initial = settings.masqueSni,
            onDismiss = { sniDialog = false },
            onSave = { vm.setMasqueSni(it); sniDialog = false },
        )
    }

    if (zeroTrustDialog) {
        ZeroTrustDialog(
            initial = settings.zeroTrust,
            onDismiss = { zeroTrustDialog = false },
            onSave = { vm.setZeroTrust(it); zeroTrustDialog = false },
        )
    }
}

@Composable
private fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(options) { option ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(option) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option == selected, onClick = { onSelect(option) })
                        Text(label(option), fontSize = 15.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun SniDialog(
    initial: String?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_masque_sni)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; error = null },
                    label = { Text(stringResource(R.string.settings_masque_sni)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.settings_masque_sni_hint),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let {
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val problem = MasqueSni.problem(text)
                if (problem != null) error = problem else onSave(text)
            }) { Text(stringResource(R.string.sni_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun ZeroTrustDialog(
    initial: ZeroTrustSettings,
    onDismiss: () -> Unit,
    onSave: (ZeroTrustSettings) -> Unit,
) {
    var team by remember(initial) { mutableStateOf(initial.team.orEmpty()) }
    var auth by remember(initial) {
        mutableStateOf(if (initial.enabled) initial.auth else ZeroTrustAuth.NONE)
    }
    var clientId by remember(initial) { mutableStateOf(initial.clientId.orEmpty()) }
    var clientSecret by remember(initial) { mutableStateOf(initial.clientSecret.orEmpty()) }
    var accessToken by remember(initial) { mutableStateOf(initial.accessToken.orEmpty()) }
    var gateway by remember(initial) { mutableStateOf(initial.gateway) }
    var error by remember { mutableStateOf<String?>(null) }
    val scheme = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.zero_trust_title)) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.zero_trust_privacy),
                    fontSize = 12.sp,
                    color = scheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = team,
                    onValueChange = { team = it; error = null },
                    label = { Text(stringResource(R.string.zero_trust_team)) },
                    supportingText = { Text(stringResource(R.string.zero_trust_team_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.zero_trust_auth),
                    fontSize = 13.sp,
                    color = scheme.onSurfaceVariant,
                )
                ZeroTrustAuth.entries.forEach { option ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { auth = option; error = null }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = auth == option,
                            onClick = { auth = option; error = null },
                        )
                        Text(zeroTrustAuthLabel(option), fontSize = 14.sp)
                    }
                }
                when (auth) {
                    ZeroTrustAuth.SERVICE_TOKEN -> {
                        OutlinedTextField(
                            value = clientId,
                            onValueChange = { clientId = it; error = null },
                            label = { Text(stringResource(R.string.zero_trust_client_id)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = clientSecret,
                            onValueChange = { clientSecret = it; error = null },
                            label = { Text(stringResource(R.string.zero_trust_client_secret)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    ZeroTrustAuth.ACCESS_TOKEN -> OutlinedTextField(
                        value = accessToken,
                        onValueChange = { accessToken = it; error = null },
                        label = { Text(stringResource(R.string.zero_trust_access_token)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ZeroTrustAuth.NONE -> Unit
                }
                Spacer(Modifier.height(2.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.zero_trust_gateway), fontSize = 14.sp)
                        Text(
                            stringResource(R.string.zero_trust_gateway_hint),
                            fontSize = 12.sp,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = gateway,
                        onCheckedChange = { gateway = it },
                        enabled = auth != ZeroTrustAuth.NONE,
                    )
                }
                error?.let {
                    Text(it, fontSize = 12.sp, color = scheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (auth == ZeroTrustAuth.NONE) {
                    onSave(ZeroTrustSettings())
                    return@TextButton
                }
                val config = ZeroTrustSettings(
                    team = team,
                    auth = auth,
                    clientId = clientId,
                    clientSecret = clientSecret,
                    accessToken = accessToken,
                    gateway = gateway,
                )
                val problem = config.validate()
                if (problem != null) error = problem else onSave(config)
            }) { Text(stringResource(R.string.zero_trust_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun zeroTrustAuthLabel(auth: ZeroTrustAuth): String = when (auth) {
    ZeroTrustAuth.NONE -> stringResource(R.string.zero_trust_auth_none)
    ZeroTrustAuth.SERVICE_TOKEN -> stringResource(R.string.zero_trust_auth_service)
    ZeroTrustAuth.ACCESS_TOKEN -> stringResource(R.string.zero_trust_auth_token)
}

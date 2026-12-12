package com.aethershield.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aethershield.AppContainer
import com.aethershield.R
import com.aethershield.core.ConnectionState
import com.aethershield.data.SettingsRepository
import com.aethershield.ui.components.AetherCard
import com.aethershield.ui.components.AetherTopBar
import com.aethershield.ui.theme.AetherText
import com.aethershield.ui.theme.Palette
import com.aethershield.ui.theme.Space
import com.aethershield.vpn.VpnController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class InstalledApp(val packageName: String, val label: String)

/**
 * Split tunneling: the package list is handed to `VpnService.Builder.addDisallowedApplication`,
 * so chosen apps use the phone's normal connection instead of the tunnel. This is an Android
 * VPN-level bypass, not a SOCKS/HTTP proxy bypass.
 */
internal class BypassViewModel(
    application: Application,
    private val settings: SettingsRepository,
) : AndroidViewModel(application) {

    private val _apps = MutableStateFlow<List<InstalledApp>?>(null)
    val apps: StateFlow<List<InstalledApp>?> = _apps.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    /** The latest DataStore write, so a reconnect cannot race ahead of a just-tapped switch. */
    private var persistJob: Job? = null

    init {
        viewModelScope.launch {
            val stored = settings.bypassPackages.first()
            // Do not overwrite a selection the user made while DataStore was still loading.
            _selected.compareAndSet(emptySet(), stored)
        }
        viewModelScope.launch {
            _apps.value = withContext(Dispatchers.IO) {
                launchableApps(getApplication())
            }
        }
    }

    fun toggle(packageName: String, enabled: Boolean) {
        val next = if (enabled) _selected.value + packageName else _selected.value - packageName
        _selected.value = next
        persistJob = viewModelScope.launch { settings.setBypassPackages(next) }
    }

    fun clear() {
        _selected.value = emptySet()
        persistJob = viewModelScope.launch { settings.setBypassPackages(emptySet()) }
    }

    /**
     * Waits for the last switch change to reach DataStore, then asks the service to rebuild the
     * TUN. It deliberately does not write [selected] again: before the initial load finishes that
     * value is empty and would erase a stored list.
     */
    fun reconnect(context: Context) {
        viewModelScope.launch {
            persistJob?.join()
            VpnController.reconnect(context)
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as Application
                BypassViewModel(app, AppContainer.settings)
            }
        }
    }
}

/**
 * Launcher apps are the ones a person can recognise and choose. Querying for the launcher
 * intent also avoids `QUERY_ALL_PACKAGES`: the manifest declares exactly this intent.
 */
private fun launchableApps(context: Context): List<InstalledApp> {
    val manager = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return manager.queryIntentActivities(launcher, 0)
        .asSequence()
        .mapNotNull { it.activityInfo?.applicationInfo }
        .filter { it.packageName != context.packageName }
        .distinctBy { it.packageName }
        .map { info ->
            val label = runCatching { manager.getApplicationLabel(info).toString() }
                .getOrDefault(info.packageName)
            InstalledApp(info.packageName, label)
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        .toList()
}

@Composable
internal fun BypassScreen(
    onBack: () -> Unit,
    vm: BypassViewModel = viewModel(factory = BypassViewModel.Factory),
) {
    val apps by vm.apps.collectAsState()
    val selected by vm.selected.collectAsState()
    val connection by AppContainer.connection.state.collectAsState()
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }

    val filtered = remember(apps, query) {
        apps.orEmpty().filter { app ->
            query.isBlank() ||
                app.label.contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = Space.screen)
            .padding(top = 12.dp, bottom = Space.section),
    ) {
        AetherTopBar(
            title = stringResource(R.string.bypass_title),
            subtitle = stringResource(R.string.bypass_subtitle),
            back = { AetherBackButton(onBack) },
        )
        Spacer(Modifier.height(12.dp))

        AetherCard {
            Text(
                stringResource(R.string.bypass_description),
                style = AetherText.body,
                color = scheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.bypass_applies_next),
                style = AetherText.label,
                color = scheme.onSurfaceVariant,
            )
            if (connection is ConnectionState.Connected) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.bypass_reconnect),
                    style = AetherText.label,
                    color = Palette.Amber,
                )
                TextButton(onClick = { vm.reconnect(context) }) {
                    Text(
                        stringResource(R.string.bypass_reconnect_now),
                        color = scheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.bypass_visibility),
                style = AetherText.label,
                color = scheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.bypass_search)) },
            shape = RoundedCornerShape(16.dp),
        )
        Spacer(Modifier.height(4.dp))

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (selected.isEmpty()) {
                    stringResource(R.string.bypass_none)
                } else {
                    pluralStringResource(R.plurals.bypass_selected, selected.size, selected.size)
                },
                style = AetherText.label,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = vm::clear,
                enabled = selected.isNotEmpty(),
            ) {
                Text(stringResource(R.string.bypass_clear), color = scheme.primary)
            }
        }

        val loaded = apps
        when {
            loaded == null -> Box(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = scheme.primary)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.bypass_loading),
                        style = AetherText.label,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            filtered.isEmpty() -> Box(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.bypass_no_apps),
                    style = AetherText.body,
                    color = scheme.onSurfaceVariant,
                )
            }

            else -> LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(filtered, key = { it.packageName }) { app ->
                    AppRow(
                        app = app,
                        checked = app.packageName in selected,
                        onToggle = { vm.toggle(app.packageName, it) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AppRow(app: InstalledApp, checked: Boolean, onToggle: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (checked) scheme.primary.copy(alpha = 0.09f) else scheme.surfaceContainer
            )
            .clickable { onToggle(!checked) }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.packageName, app.label)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(app.label, style = AetherText.body, color = scheme.onSurface)
            Text(
                app.packageName,
                style = AetherText.label,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onToggle,
        )
    }
}

@Composable
private fun AppIcon(packageName: String, label: String) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, packageName) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager.getApplicationIcon(packageName)
                    .toBitmap(width = 96, height = 96)
                    .asImageBitmap()
            }.getOrNull()
        }
    }
    val shape = RoundedCornerShape(10.dp)
    val icon = bitmap
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = Modifier.size(40.dp).clip(shape),
        )
    } else {
        Box(
            Modifier
                .size(40.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label.take(1).uppercase(),
                style = AetherText.body,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

package com.aethershield.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.annotation.StringRes
import com.aethershield.AppContainer
import com.aethershield.R
import com.aethershield.core.ThemeMode
import com.aethershield.update.UpdateChecker
import com.aethershield.update.UpdateInfo
import com.aethershield.ui.components.GlyphLines
import com.aethershield.ui.theme.AetherShieldTheme
import com.aethershield.ui.theme.AetherText
import com.aethershield.ui.theme.Radius
import com.aethershield.ui.theme.Space

/** Every destination, including the ones reached from elsewhere rather than a tab. */
enum class Route { HOME, SHARING, LOGS, SETTINGS, BYPASS, ABOUT }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val theme by AppContainer.settings.themeMode.collectAsState(initial = ThemeMode.SYSTEM)
            AetherShieldTheme(theme) { AetherShieldApp() }
        }
    }
}

@Composable
fun AetherShieldApp() {
    var route by rememberSaveable { mutableStateOf(Route.HOME) }
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val startUpdate = rememberUpdateStarter()

    // A newer signed release is offered once when the app opens. The check honours the
    // Automatic updates switch in About; pressing "Check now" there always works.
    var offered by remember { mutableStateOf<UpdateInfo?>(null) }
    LaunchedEffect(context) {
        offered = UpdateChecker.checkOnLaunch(context)
    }

    offered?.let { info ->
        AlertDialog(
            onDismissRequest = { offered = null },
            title = { Text(stringResource(R.string.update_available)) },
            text = { Text(stringResource(R.string.update_prompt_body, info.version)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        offered = null
                        startUpdate(info)
                    }
                ) {
                    Text(stringResource(R.string.about_update_install))
                }
            },
            dismissButton = {
                TextButton(onClick = { offered = null }) {
                    Text(stringResource(R.string.update_later))
                }
            },
        )
    }

    // System Back is a page action, not "close the app": Bypass returns to Settings and every
    // other non-Home route returns Home.
    BackHandler(enabled = route != Route.HOME) {
        route = if (route == Route.BYPASS) Route.SETTINGS else Route.HOME
    }

    // Scaffold already consumes the system-bar insets (contentWindowInsets); adding
    // statusBarsPadding() here as well double-padded the header on edge-to-edge devices.
    Scaffold(
        containerColor = scheme.background,
        bottomBar = {
            AetherBottomNavigation(current = route, onSelect = { route = it })
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (route) {
                Route.HOME -> HomeScreen(
                    onOpenSharing = { route = Route.SHARING },
                    onOpenSettings = { route = Route.SETTINGS },
                    onOpenLogs = { route = Route.LOGS },
                    onOpenAbout = { route = Route.ABOUT },
                )

                Route.LOGS -> LogsScreen()
                Route.SETTINGS -> SettingsScreen(
                    onOpenSharing = { route = Route.SHARING },
                    onOpenBypass = { route = Route.BYPASS },
                    onOpenLogs = { route = Route.LOGS },
                    onOpenAbout = { route = Route.ABOUT },
                )

                Route.SHARING -> SharingScreen(onBack = { route = Route.HOME })
                Route.BYPASS -> BypassScreen(onBack = { route = Route.SETTINGS })
                Route.ABOUT -> AboutScreen(onBack = { route = Route.HOME })
            }
        }
    }
}

private data class NavItem(
    val route: Route,
    @param:StringRes val label: Int,
    val icon: @Composable (androidx.compose.ui.graphics.Color) -> Unit,
)

@Composable
private fun AetherBottomNavigation(current: Route, onSelect: (Route) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val items = listOf(
        NavItem(Route.HOME, R.string.nav_home) { tint ->
            Icon(Icons.Default.Home, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
        },
        NavItem(Route.SHARING, R.string.nav_sharing) { tint ->
            Icon(Icons.Default.Share, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
        },
        NavItem(Route.LOGS, R.string.nav_logs) { tint ->
            GlyphLines(tint = tint, modifier = Modifier.size(21.dp))
        },
        NavItem(Route.SETTINGS, R.string.nav_settings) { tint ->
            Icon(Icons.Default.Settings, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
        },
    )

    Box(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = Space.standard, vertical = 8.dp)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radius.nav))
                .background(scheme.surfaceContainer)
                .border(1.dp, scheme.outline.copy(alpha = 0.5f), RoundedCornerShape(Radius.nav))
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            items.forEach { item ->
                // Bypass is a child of Settings, so keep Settings lit while it is open.
                val selected = current == item.route ||
                    (current == Route.BYPASS && item.route == Route.SETTINGS)
                val tint = if (selected) scheme.primary else scheme.onSurfaceVariant
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(Radius.small))
                        .clickable { onSelect(item.route) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(Radius.small))
                            .background(
                                if (selected) scheme.primary.copy(alpha = 0.14f)
                                else androidx.compose.ui.graphics.Color.Transparent
                            )
                            .padding(horizontal = 14.dp, vertical = 3.dp),
                    ) {
                        item.icon(tint)
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(stringResource(item.label), style = AetherText.label, color = tint)
                }
            }
        }
    }
}

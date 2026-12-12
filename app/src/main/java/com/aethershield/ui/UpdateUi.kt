package com.aethershield.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.aethershield.update.UpdateInfo
import com.aethershield.update.UpdateInstaller

/**
 * Starts a download now, or asks Android for the "install unknown apps" grant first and starts
 * it when the user comes back. Returned from a Composable so both About and the launch prompt
 * behave identically.
 */
@Composable
internal fun rememberUpdateStarter(): (UpdateInfo) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<UpdateInfo?>(null) }

    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val info = pending
        pending = null
        if (info != null && !UpdateInstaller.needsInstallPermission(context)) {
            UpdateInstaller.downloadAndInstall(context, info)
        }
    }

    return remember(context, permission) {
        { info ->
            if (UpdateInstaller.needsInstallPermission(context)) {
                pending = info
                permission.launch(UpdateInstaller.permissionIntent(context))
            } else {
                UpdateInstaller.downloadAndInstall(context, info)
            }
        }
    }
}

package com.aethershield.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/**
 * Receives the result of a [PackageInstaller] commit. When Android asks for the user's
 * confirmation, the installer Intent is launched here; the system install screen does the
 * actual install, and its result comes back to this receiver.
 */
class UpdateInstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        UpdateInstaller.onInstallStatus(status, message)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
            }
            if (confirm == null) {
                UpdateInstaller.onInstallStatus(
                    PackageInstaller.STATUS_FAILURE,
                    "Android did not provide an install screen",
                )
                return
            }
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(confirm) }
                .onFailure {
                    UpdateInstaller.onInstallStatus(
                        PackageInstaller.STATUS_FAILURE,
                        "Could not open Android's installer",
                    )
                }
        }
    }
}

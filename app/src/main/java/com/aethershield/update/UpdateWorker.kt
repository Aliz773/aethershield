package com.aethershield.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aethershield.R
import com.aethershield.ui.MainActivity
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub for a newer release. WorkManager owns the timing: Android decides when a
 * periodic job may actually run, so this is a "check about once a day", not a guarantee.
 */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {

    override fun doWork(): Result {
        // The switch in About disables automatic checks; an explicit "Check now" still runs.
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        if (!manual && !UpdateStore.autoUpdate(applicationContext)) return Result.success()

        UpdateStore.markChecking(applicationContext)
        return when (val result = UpdateSource.fetch(UpdateStore.cache(applicationContext))) {
            is UpdateSource.Fetch.New -> {
                UpdateStore.save(applicationContext, result.info, result.etag, result.body)
                notifyIfNewer(result.info)
                Result.success()
            }
            UpdateSource.Fetch.NotModified -> {
                UpdateStore.saveNotModified(applicationContext)
                Result.success()
            }
            is UpdateSource.Fetch.Failed -> {
                UpdateStore.markError(applicationContext, result.message)
                // A rate limit or a flaky network deserves a backoff retry. A bad answer or a
                // 404 does not; retrying it would only hammer GitHub.
                if (result.retryable && runAttemptCount < MAX_RETRIES) {
                    Result.retry()
                } else {
                    Result.failure()
                }
            }
        }
    }

    private fun notifyIfNewer(info: UpdateInfo) {
        val installed = runCatching {
            applicationContext.packageManager
                .getPackageInfo(applicationContext.packageName, 0).versionName
        }.getOrNull() ?: return
        if (VersionMath.isNewer(info.version, installed)) {
            UpdateNotifier.notify(applicationContext, installed, info.version)
        }
    }

    companion object {
        private const val MAX_RETRIES = 3

        /** Marks a one-off user-requested check, which bypasses the automatic-updates switch. */
        internal const val KEY_MANUAL = "manual"
    }
}

object UpdateScheduler {

    private const val PERIODIC_WORK = "aethershield-update-check"
    private const val MANUAL_WORK = "aethershield-update-check-now"

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(24, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.HOURS)
            .build()
        runCatching {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }

    /** The explicit "check now" a user can press; the result lands in [UpdateStore]. */
    fun checkNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setInputData(workDataOf(UpdateCheckWorker.KEY_MANUAL to true))
            // A manual check should not pile up if the user taps twice; replace the previous
            // one. Exponential backoff handles a temporary GitHub rate limit.
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        val queued = runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(
                MANUAL_WORK,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
        if (queued.isFailure) {
            UpdateStore.markError(context, "The background checker is unavailable")
        }
    }
}

object UpdateNotifier {

    private const val CHANNEL = "updates"
    private const val ID = 42

    fun notify(context: Context, installed: String, latest: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return // the in-app update row still shows it
        }

        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.updates_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(R.string.update_available))
            .setContentText(context.getString(R.string.update_notification_body, installed, latest))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { manager.notify(ID, notification) }
    }
}

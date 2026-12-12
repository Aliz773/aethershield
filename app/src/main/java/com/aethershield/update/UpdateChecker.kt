package com.aethershield.update

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * The launch-time update path. It shares [UpdateSource] and [UpdateStore] with the daily
 * WorkManager check, but runs as a normal coroutine so the Activity can show a confirmation
 * dialog as soon as the answer arrives.
 *
 * The launch check is deliberately cheap: a cached newer release is reused, and an older
 * answer is refreshed with the stored ETag, which normally costs one empty 304 response.
 */
object UpdateChecker {

    private val gate = Mutex()
    private val launchFreshnessMs = TimeUnit.HOURS.toMillis(6)

    suspend fun checkOnLaunch(context: Context): UpdateInfo? {
        if (!UpdateStore.autoUpdate(context)) return null
        val installed = installedVersion(context) ?: return null
        val cached = UpdateStore.current(context)
        val cachedUpdate = cached?.toUpdateInfo()
            ?.takeIf { it.canInstall && VersionMath.isNewer(it.version, installed) }

        if (cachedUpdate != null &&
            System.currentTimeMillis() - (cached?.checkedAt ?: 0L) < launchFreshnessMs
        ) {
            return cachedUpdate
        }
        return check(context, installed) ?: cachedUpdate
    }

    /**
     * Fetches the latest release and returns it only when it is genuinely newer than
     * [installed] and has an APK this device can install. Errors are stored for About but do
     * not interrupt startup.
     */
    suspend fun check(context: Context, installed: String? = installedVersion(context)): UpdateInfo? {
        if (installed == null) return null
        return withContext(Dispatchers.IO) {
            gate.withLock {
                UpdateStore.markChecking(context)
                when (val result = UpdateSource.fetch(UpdateStore.cache(context))) {
                    is UpdateSource.Fetch.New -> {
                        UpdateStore.save(context, result.info, result.etag, result.body)
                        result.info.takeIf {
                            it.canInstall && VersionMath.isNewer(it.version, installed)
                        }
                    }
                    UpdateSource.Fetch.NotModified -> {
                        UpdateStore.saveNotModified(context)
                        UpdateStore.current(context)?.toUpdateInfo()
                            ?.takeIf {
                                it.canInstall && VersionMath.isNewer(it.version, installed)
                            }
                    }
                    is UpdateSource.Fetch.Failed -> {
                        UpdateStore.markError(context, result.message)
                        null
                    }
                }
            }
        }
    }

    fun installedVersion(context: Context): String? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull()
}

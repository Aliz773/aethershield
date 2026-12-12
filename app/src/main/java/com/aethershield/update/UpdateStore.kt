package com.aethershield.update

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Remembers the last release GitHub reported and the HTTP cache that goes with it, so the UI
 * can show an update without a network call and the next request can be conditional.
 *
 * The state is a [StateFlow]: the About screen observes it instead of polling SharedPreferences.
 */
object UpdateStore {

    private const val PREFS = "aethershield_updates"
    private const val KEY_VERSION = "latest_version"
    private const val KEY_NOTES = "latest_notes"
    private const val KEY_URL = "latest_url"
    private const val KEY_APK = "latest_apk"
    private const val KEY_APK_SHA = "latest_apk_sha"
    private const val KEY_CHECKED = "checked_at"
    private const val KEY_ERROR = "last_error"
    private const val KEY_ETAG = "http_etag"
    private const val KEY_BODY = "http_body"
    private const val KEY_AUTO_UPDATE = "auto_update"

    data class Known(
        val version: String,
        val notes: String,
        val releaseUrl: String,
        val apkUrl: String?,
        val apkSha256: String?,
        val checkedAt: Long,
    )

    /** What the screen shows: the last known release, whether a check is running, and errors. */
    data class Snapshot(
        val known: Known?,
        val checking: Boolean,
        val error: String?,
    )

    data class Cache(val etag: String?, val body: String?)

    private val _state = MutableStateFlow<Snapshot?>(null)
    private val stateLock = Any()

    /** Initializes from disk once, then returns the same process-wide flow. */
    fun observe(context: Context): StateFlow<Snapshot?> {
        synchronized(stateLock) {
            if (_state.value == null) _state.value = read(context)
        }
        return _state.asStateFlow()
    }

    fun markChecking(context: Context) {
        synchronized(stateLock) {
            val current = read(context)
            _state.value = current.copy(checking = true, error = null)
        }
    }

    fun save(context: Context, info: UpdateInfo, etag: String?, body: String) {
        val now = System.currentTimeMillis()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_VERSION, info.version)
            putString(KEY_NOTES, info.notes)
            putString(KEY_URL, info.releaseUrl)
            putString(KEY_APK, info.apkUrl)
            putString(KEY_APK_SHA, info.apkSha256)
            putLong(KEY_CHECKED, now)
            remove(KEY_ERROR)
            putString(KEY_ETAG, etag)
            putString(KEY_BODY, body)
        }
        synchronized(stateLock) {
            _state.value = Snapshot(
                known = Known(
                    info.version,
                    info.notes,
                    info.releaseUrl,
                    info.apkUrl,
                    info.apkSha256,
                    now,
                ),
                checking = false,
                error = null,
            )
        }
    }

    /** A 304 means the cached release is still current; only the check time moved. */
    fun saveNotModified(context: Context) {
        val now = System.currentTimeMillis()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putLong(KEY_CHECKED, now)
            remove(KEY_ERROR)
        }
        synchronized(stateLock) {
            _state.value = read(context)
        }
    }

    fun markError(context: Context, message: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_ERROR, message)
        }
        synchronized(stateLock) {
            _state.value = read(context).copy(checking = false, error = message)
        }
    }

    fun cache(context: Context): Cache {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Cache(
            etag = prefs.getString(KEY_ETAG, null),
            body = prefs.getString(KEY_BODY, null),
        )
    }

    /** The last release GitHub reported, without comparing it to the installed version. */
    fun current(context: Context): Known? = read(context).known

    /**
     * Check on app entry and offer a download. The install itself still asks Android for
     * confirmation; this switch never installs anything silently.
     */
    fun autoUpdate(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_UPDATE, true)

    fun setAutoUpdate(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putBoolean(KEY_AUTO_UPDATE, enabled)
        }
    }

    private fun read(context: Context): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val version = prefs.getString(KEY_VERSION, null)
        val known = version?.let {
            Known(
                version = it,
                notes = prefs.getString(KEY_NOTES, "").orEmpty(),
                releaseUrl = prefs.getString(KEY_URL, "").orEmpty(),
                apkUrl = prefs.getString(KEY_APK, null),
                apkSha256 = prefs.getString(KEY_APK_SHA, null),
                checkedAt = prefs.getLong(KEY_CHECKED, 0L),
            )
        }
        return Snapshot(known = known, checking = false, error = prefs.getString(KEY_ERROR, null))
    }

    /** True when the remembered release is newer than [installedVersion]. */
    fun hasUpdate(context: Context, installedVersion: String): Known? =
        read(context).known?.takeIf { VersionMath.isNewer(it.version, installedVersion) }
}

/** The stored release in the shape the downloader and the launch prompt expect. */
fun UpdateStore.Known.toUpdateInfo(): UpdateInfo = UpdateInfo(
    version = version,
    notes = notes,
    releaseUrl = releaseUrl,
    apkUrl = apkUrl,
    apkSha256 = apkSha256,
)

package com.aethershield.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads a release APK and hands it to Android's [PackageInstaller].
 *
 * Nothing here installs silently: [PackageInstaller] shows its own confirmation screen, and
 * the download is refused unless GitHub's SHA-256 and the APK's signing certificate both match.
 * The download lives in an object-owned scope so navigating away from About does not cancel it.
 */
object UpdateInstaller {

    sealed interface State {
        data object Idle : State
        data class Downloading(val downloaded: Long, val total: Long) : State {
            /** null when GitHub does not send a Content-Length. */
            val fraction: Float?
                get() = total.takeIf { it > 0 }?.let { (downloaded.toFloat() / it).coerceIn(0f, 1f) }
        }
        data object Installing : State
        data object PermissionRequired : State
        data class Failed(val message: String) : State
    }

    private const val MAX_APK_BYTES = 300L * 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val PROGRESS_STEP_MS = 200L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null

    fun needsInstallPermission(context: Context): Boolean =
        !context.packageManager.canRequestPackageInstalls()

    fun permissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            "package:${context.packageName}".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun downloadAndInstall(context: Context, info: UpdateInfo) {
        val app = context.applicationContext
        if (job?.isActive == true) return

        val url = info.apkUrl
        if (url.isNullOrBlank()) {
            _state.value = State.Failed("This release has no APK for this device.")
            return
        }
        if (!url.startsWith("https://", ignoreCase = true)) {
            _state.value = State.Failed("The update URL is not HTTPS.")
            return
        }
        if (needsInstallPermission(app)) {
            _state.value = State.PermissionRequired
            return
        }

        job = scope.launch {
            val dir = File(app.cacheDir, "updates").apply { mkdirs() }
            // A previous process may have died mid-download; never resume a partial file.
            dir.listFiles()?.forEach { it.delete() }
            val safeVersion = info.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(dir, "AetherShield-$safeVersion.apk")
            val part = File(dir, target.name + ".part")
            try {
                val expected = info.apkSha256?.lowercase()
                if (expected == null || expected.length != 64) {
                    fail("This release has no SHA-256 digest; use the release page.")
                    return@launch
                }

                val actual = download(url, part)
                if (actual != expected) {
                    fail("The download did not match GitHub's SHA-256.")
                    return@launch
                }
                if (!part.renameTo(target)) {
                    fail("Could not finish the update download.")
                    return@launch
                }
                verifyPackage(app, target)
                install(app, target)
            } catch (e: CancellationException) {
                part.delete()
                target.delete()
                throw e
            } catch (e: Exception) {
                part.delete()
                target.delete()
                fail(e.message ?: "The update download failed.")
            }
        }
    }

    /** Removes a failed download and returns the card to its normal state. */
    fun clearError() {
        if (_state.value is State.Failed) _state.value = State.Idle
    }

    fun cancel() {
        job?.cancel()
        job = null
        _state.value = State.Idle
    }

    /** Called by [UpdateInstallReceiver] with PackageInstaller's status broadcast. */
    internal fun onInstallStatus(status: Int, message: String?) {
        _state.value = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION,
            PackageInstaller.STATUS_SUCCESS,
            -> State.Installing
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                State.Failed(message ?: "The installation was cancelled.")
            else -> State.Failed(message ?: "Android could not install the update.")
        }
    }

    private fun download(url: String, destination: File): String {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("User-Agent", "AetherShield")
            }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("GitHub answered HTTP $code")
            }
            val total = connection.contentLengthLong
            if (total > MAX_APK_BYTES) {
                throw IOException("The update is larger than this app allows")
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastUpdate = 0L
            _state.value = State.Downloading(0, total.coerceAtLeast(0))

            connection.inputStream.use { input ->
                destination.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            throw IOException("The update is larger than this app allows")
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate >= PROGRESS_STEP_MS) {
                            lastUpdate = now
                            _state.value = State.Downloading(downloaded, total.coerceAtLeast(0))
                        }
                    }
                }
            }
            _state.value = State.Downloading(downloaded, total.coerceAtLeast(downloaded))
            return digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    /**
     * A matching checksum only proves the bytes are GitHub's; this also proves those bytes are
     * an APK for this package signed by the same key Android already trusts. The installer
     * would reject a mismatch anyway, but failing here produces a useful message.
     */
    private fun verifyPackage(context: Context, apk: File) {
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(
            apk.absolutePath,
            PackageManager.GET_SIGNING_CERTIFICATES,
        ) ?: throw IOException("The downloaded file is not a valid APK")
        if (archive.packageName != context.packageName) {
            throw IOException("The downloaded APK belongs to another app")
        }
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (archive.longVersionCode <= installed.longVersionCode) {
            throw IOException("The downloaded APK is not newer than the installed one")
        }

        val downloadedSigners = archive.signingInfo?.apkContentsSigners?.map { it.sha256() }?.toSet()
            ?: throw IOException("The downloaded APK is not signed")
        val installedSigners = installed.signingInfo?.apkContentsSigners?.map { it.sha256() }?.toSet()
            ?: throw IOException("The installed app is not signed")
        if (downloadedSigners != installedSigners) {
            throw IOException("The downloaded APK is signed for a different app")
        }
    }

    private fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL,
        ).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    apk.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                val intent = Intent(context, UpdateInstallReceiver::class.java)
                    .setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                session.commit(pending.intentSender)
            }
            _state.value = State.Installing
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    private fun fail(message: String) {
        _state.value = State.Failed(message)
    }

    private fun android.content.pm.Signature.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(toByteArray())
            .joinToString("") { "%02x".format(it) }
}

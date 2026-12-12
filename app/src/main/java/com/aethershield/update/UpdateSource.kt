package com.aethershield.update

import android.os.Build
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A published release that is newer than what is installed. */
data class UpdateInfo(
    val version: String,
    val notes: String,
    val releaseUrl: String,
    /** The APK for this device's ABI, or the universal one; null when none matches. */
    val apkUrl: String?,
    /** GitHub's SHA-256 for [apkUrl], used before an install is ever offered. */
    val apkSha256: String?,
) {
    /**
     * In-app installation is offered only for a complete answer; without both the APK and a
     * full digest the release page is the safe route.
     */
    val canInstall: Boolean
        get() = !apkUrl.isNullOrBlank() && apkSha256?.length == 64
}

/**
 * Reads the project's published releases from the GitHub API.
 *
 * Requests are conditional: the ETag saved with the last answer is sent as `If-None-Match`,
 * so the normal daily check usually costs one empty 304 response instead of a full body.
 * An unauthenticated GitHub API allows only about 60 requests per hour per address, so a
 * rate-limit answer is reported as retryable and never becomes a silent "no update".
 *
 * Gson is used instead of Android's `org.json`: `org.json` is only a stub in JVM unit tests,
 * which made the release-selection logic above impossible to test without a device.
 */
object UpdateSource {

    const val OWNER = "Aliz773"
    const val REPO = "aethershield"

    private const val ENDPOINT = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    private const val TIMEOUT_MS = 8_000
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024

    sealed interface Fetch {
        data class New(val info: UpdateInfo, val etag: String?, val body: String) : Fetch
        data object NotModified : Fetch
        data class Failed(val message: String, val retryable: Boolean) : Fetch
    }

    /** Blocking; call from a background dispatcher or a Worker. */
    fun fetch(cache: UpdateStore.Cache, abis: List<String> = Build.SUPPORTED_ABIS.toList()): Fetch {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "AetherShield")
                cache.etag?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("If-None-Match", it)
                }
            }
            when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> Fetch.NotModified
                HttpURLConnection.HTTP_OK -> {
                    val body = connection.inputStream.bufferedReader().use { reader ->
                        readLimited(reader, MAX_BODY_BYTES) ?: return Fetch.Failed(
                            "GitHub sent an unexpectedly large answer", retryable = false
                        )
                    }
                    val info = parse(body, abis)
                    if (info == null) {
                        Fetch.Failed("GitHub sent an answer this app could not read", retryable = true)
                    } else {
                        Fetch.New(info, connection.getHeaderField("ETag"), body)
                    }
                }
                403, 429 -> Fetch.Failed(
                    "GitHub is limiting update checks for a while", retryable = true
                )
                in 500..599 -> Fetch.Failed(
                    "GitHub is having a problem (HTTP $code)", retryable = true
                )
                else -> Fetch.Failed("GitHub answered HTTP $code", retryable = false)
            }
        } catch (_: IOException) {
            Fetch.Failed("No network connection to GitHub", retryable = true)
        } catch (_: Exception) {
            Fetch.Failed("The update check failed", retryable = true)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    internal fun parse(body: String, abis: List<String> = emptyList()): UpdateInfo? {
        val json = runCatching { JsonParser.parseString(body) }.getOrNull() as? JsonObject
            ?: return null
        // Drafts never reach this endpoint; a prerelease is not something to push on users.
        if (json.bool("draft") || json.bool("prerelease")) return null

        val tag = json.string("tag_name")?.ifBlank { null } ?: return null
        val asset = pickApk(json, abis)

        return UpdateInfo(
            version = tag.trim().removePrefix("v").removePrefix("V"),
            notes = json.string("body").orEmpty(),
            releaseUrl = json.string("html_url").orEmpty(),
            apkUrl = asset?.string("browser_download_url")?.takeIf { it.isNotBlank() },
            apkSha256 = asset?.string("digest")
                ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
                ?.substringAfter(':'),
        )
    }

    /**
     * Release assets are named `AetherShield-<tag>-<abi>.apk`, where `<abi>` is
     * `arm64-v8a`, `armeabi-v7a`, or `universal`. A universal APK is always preferred: it
     * installs on every supported phone. Otherwise the device's own ABI order wins. An APK
     * from a different ABI is never offered.
     */
    private fun pickApk(json: JsonObject, abis: List<String>): JsonObject? {
        val assets = json.array("assets") ?: return null
        val apks = assets.mapNotNull { it as? JsonObject }
            .filter { it.string("name")?.endsWith(".apk", ignoreCase = true) == true }

        apks.firstOrNull { it.string("name").orEmpty().contains("universal", ignoreCase = true) }
            ?.let { return it }

        for (abi in abis) {
            apks.firstOrNull {
                it.string("name").orEmpty().contains(abi, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.bool(name: String): Boolean =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false

    private fun JsonObject.array(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    /** Reads at most [limit] characters and returns null if the stream is longer. */
    private fun readLimited(reader: java.io.Reader, limit: Int): String? {
        val builder = StringBuilder()
        val buffer = CharArray(8 * 1024)
        while (builder.length <= limit) {
            val read = reader.read(buffer)
            if (read < 0) return builder.toString()
            builder.append(buffer, 0, read)
        }
        return null
    }
}

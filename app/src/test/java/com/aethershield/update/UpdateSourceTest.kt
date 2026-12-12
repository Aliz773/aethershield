package com.aethershield.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSourceTest {

    private fun release(vararg assets: Pair<String, String>): String {
        val list = assets.joinToString(",") { (name, digest) ->
            """
            {"name":"$name","browser_download_url":"https://example.test/$name","digest":"$digest"}
            """.trimIndent()
        }
        return """
        {
          "tag_name": "v1.4",
          "html_url": "https://github.com/Aliz773/AetherShield/releases/tag/v1.4",
          "body": "notes",
          "draft": false,
          "prerelease": false,
          "assets": [$list]
        }
        """.trimIndent()
    }

    @Test
    fun aUniversalApkIsPreferred() {
        val info = requireNotNull(
            UpdateSource.parse(
                release(
                    "AetherShield-v1.4-armeabi-v7a.apk" to "sha256:aaa",
                    "AetherShield-v1.4-arm64-v8a.apk" to "sha256:bbb",
                    "AetherShield-v1.4-universal.apk" to "sha256:ccc",
                ),
                abis = listOf("arm64-v8a", "armeabi-v7a"),
            )
        )

        assertEquals("1.4", info.version)
        assertEquals("https://example.test/AetherShield-v1.4-universal.apk", info.apkUrl)
        assertEquals("ccc", info.apkSha256)
    }

    @Test
    fun theDeviceAbiOrderDecidesWithoutAUniversalApk() {
        val body = release(
            "AetherShield-v1.4-armeabi-v7a.apk" to "sha256:aaa",
            "AetherShield-v1.4-arm64-v8a.apk" to "sha256:bbb",
        )

        val arm64 = requireNotNull(UpdateSource.parse(body, listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("https://example.test/AetherShield-v1.4-arm64-v8a.apk", arm64.apkUrl)

        val oldPhone = requireNotNull(UpdateSource.parse(body, listOf("armeabi-v7a")))
        assertEquals("https://example.test/AetherShield-v1.4-armeabi-v7a.apk", oldPhone.apkUrl)
    }

    @Test
    fun aDifferentAbiIsNeverOffered() {
        val info = requireNotNull(
            UpdateSource.parse(
                release("AetherShield-v1.4-x86_64.apk" to "sha256:aaa"),
                abis = listOf("arm64-v8a", "armeabi-v7a"),
            )
        )
        assertNull("there is no installable asset for this device", info.apkUrl)
    }

    @Test
    fun anAssetWithoutAFullDigestIsNeverInstalledAutomatically() {
        val info = requireNotNull(
            UpdateSource.parse(
                release("AetherShield-v1.4-universal.apk" to "sha256:aaa"),
                abis = listOf("arm64-v8a"),
            )
        )
        assertEquals("https://example.test/AetherShield-v1.4-universal.apk", info.apkUrl)
        assertFalse("a truncated checksum must not count as verification", info.canInstall)
    }

    @Test
    fun aCompleteDigestMakesTheReleaseInstallable() {
        val sha = "a".repeat(64)
        val info = requireNotNull(
            UpdateSource.parse(
                release("AetherShield-v1.4-universal.apk" to "sha256:$sha"),
                abis = listOf("arm64-v8a"),
            )
        )
        assertTrue(info.canInstall)
        assertEquals(sha, info.apkSha256)
    }

    @Test
    fun malformedOrUnwantedReleasesAreRejected() {
        assertNull(UpdateSource.parse("not json"))
        assertNull(UpdateSource.parse("""{"tag_name":""}"""))
        assertNull(
            UpdateSource.parse(
                release("AetherShield-v1.4-universal.apk" to "sha256:aaa")
                    .replace("\"prerelease\": false", "\"prerelease\": true")
            )
        )
    }
}

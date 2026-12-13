package com.aethershield.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A team is only usable with one complete headless sign-in method. An incomplete configuration
 * must stop before the core starts, otherwise it asks for an email code on a stdin that does
 * not exist and the tunnel never comes up.
 */
class ZeroTrustSettingsTest {

    private val token = "eyJhbGciOiJSUzI1NiJ9.eyJleHAiOjk5OTk5OTk5OTl9.c2lnbmF0dXJlLXZhbHVl"

    @Test
    fun offByDefault() {
        assertNull(ZeroTrustSettings().validate())
        assertNull(ZeroTrustSettings.normalizeTeam(null))
    }

    @Test
    fun teamNamesAcceptTheDashboardForms() {
        assertEquals("acme", ZeroTrustSettings.normalizeTeam("acme"))
        assertEquals("acme", ZeroTrustSettings.normalizeTeam(" https://ACME.cloudflareaccess.com/warp "))
        assertEquals("my-team", ZeroTrustSettings.normalizeTeam("my-team.cloudflareaccess.com"))
        assertEquals("a_b", ZeroTrustSettings.normalizeTeam("a_b"))
        assertEquals("a path is discarded", "acme", ZeroTrustSettings.normalizeTeam("acme/extra"))
        assertEquals("acme", ZeroTrustSettings.normalizeTeam("acme.cloudflareaccess.com/"))
        assertNull(ZeroTrustSettings.normalizeTeam("bad team"))
        assertNull("the core's team parser is ASCII-only", ZeroTrustSettings.normalizeTeam("تیم"))
        assertNull(ZeroTrustSettings.normalizeTeam("acme.cloudflareaccess.com."))
    }

    @Test
    fun aServiceTokenNeedsBothHalves() {
        val one = ZeroTrustSettings(
            team = "acme",
            auth = ZeroTrustAuth.SERVICE_TOKEN,
            clientId = "id",
        )
        val complete = one.copy(clientSecret = "secret")

        assertNotNull(one.validate())
        assertNull(complete.validate())
    }

    @Test
    fun anEnrolmentTokenMustLookLikeAJwt() {
        val bad = ZeroTrustSettings(
            team = "acme",
            auth = ZeroTrustAuth.ACCESS_TOKEN,
            accessToken = "short",
        )
        val good = bad.copy(accessToken = token)

        assertNotNull(bad.validate())
        assertNull(good.validate())
    }

    @Test
    fun aTeamWithoutAMethodIsRejected() {
        assertNotNull(ZeroTrustSettings(team = "acme", auth = ZeroTrustAuth.NONE).validate())
        assertNotNull(
            ZeroTrustSettings(team = "", auth = ZeroTrustAuth.ACCESS_TOKEN, accessToken = token)
                .validate()
        )
    }

    @Test
    fun controlCharactersNeverReachTheEnvironment() {
        val settings = ZeroTrustSettings(
            team = "acme",
            auth = ZeroTrustAuth.SERVICE_TOKEN,
            clientId = "id\nINJECTED",
            clientSecret = "secret",
        )

        assertNotNull(settings.validate())
    }
}

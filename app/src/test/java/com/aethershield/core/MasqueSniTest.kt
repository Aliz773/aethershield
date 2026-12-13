package com.aethershield.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The core stops at startup on an invalid `--masque-sni`, so the app must reject it first. */
class MasqueSniTest {

    @Test
    fun blankAndAutoMeanTheCoresOwnRotation() {
        assertNull(MasqueSni.normalize(null))
        assertNull(MasqueSni.normalize("  "))
        assertNull(MasqueSni.normalize("AUTO"))
        assertNull(MasqueSni.problem(null))
        assertNull(MasqueSni.problem(" auto "))
    }

    @Test
    fun namesAreTrimmedLowerCasedDeduplicatedAndHaveOneTrailingDotRemoved() {
        assertEquals(
            "www.cloudflare.com,consumer-masque.cloudflareclient.com",
            MasqueSni.normalize(
                " WWW.Cloudflare.com., consumer-masque.cloudflareclient.com,www.cloudflare.com "
            ),
        )
    }

    @Test
    fun aCommaSeparatedListOfDomainsIsAccepted() {
        assertNull(MasqueSni.problem("www.cloudflare.com,cdnjs.cloudflare.com,imagedelivery.net"))
    }

    @Test
    fun emptyEntriesAndAutoInsideAListAreRejected() {
        assertNotNull(MasqueSni.problem("www.cloudflare.com,"))
        assertNotNull(MasqueSni.problem(",www.cloudflare.com"))
        assertNotNull(MasqueSni.problem("auto,www.cloudflare.com"))
    }

    @Test
    fun ipAddressesAndMalformedLabelsAreRejected() {
        assertNotNull(MasqueSni.problem("1.1.1.1"))
        assertNotNull(MasqueSni.problem("2606:4700::1111"))
        assertNotNull(MasqueSni.problem("bad name.example"))
        assertNotNull(MasqueSni.problem("example..com"))
        assertNotNull("the core's parser is ASCII-only", MasqueSni.problem("namé.example"))
    }

    @Test
    fun aLabelLongerThanSixtyThreeBytesIsRejected() {
        assertNotNull(MasqueSni.problem("a".repeat(64) + ".example"))
    }

    @Test
    fun hyphensAtTheEdgeAreAcceptedBecauseTheCoreAcceptsThem() {
        assertNull(MasqueSni.problem("-leading.example"))
        assertNull(MasqueSni.problem("trailing-.example"))
    }

    @Test
    fun underscoresAreAllowedBecauseTheCoreAllowsThem() {
        assertNull(MasqueSni.problem("_service.example"))
    }
}

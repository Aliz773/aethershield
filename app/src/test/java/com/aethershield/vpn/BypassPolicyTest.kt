package com.aethershield.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class BypassPolicyTest {

    @Test
    fun theAppItselfIsNeverPassedToTheBuilder() {
        assertEquals(
            listOf("com.example.bank", "com.example.tv"),
            BypassPolicy.packages(
                selected = listOf("com.example.bank", "com.aethershield", "com.example.tv"),
                selfPackage = "com.aethershield",
            ),
        )
    }

    @Test
    fun blanksDuplicatesAndOrderDoNotReachTheBuilder() {
        assertEquals(
            listOf("com.example.bank", "com.example.tv"),
            BypassPolicy.packages(
                selected = listOf(" com.example.tv ", "", "com.example.bank", "com.example.tv"),
                selfPackage = "com.aethershield",
            ),
        )
    }

    @Test
    fun anEmptyListMeansEveryAppUsesTheVpn() {
        assertEquals(emptyList<String>(), BypassPolicy.packages(emptyList(), "com.aethershield"))
    }
}

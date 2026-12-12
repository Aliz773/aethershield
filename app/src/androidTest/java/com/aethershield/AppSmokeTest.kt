package com.aethershield

import android.content.ComponentName
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aethershield.qs.VpnTileService
import com.aethershield.vpn.AetherShieldVpnService
import com.aethershield.widget.VpnWidgetProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies the security-relevant parts of the installed manifest, not just the package name. */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val pm get() = context.packageManager

    @Test
    fun theVpnServiceIsDeclaredAndNotExported() {
        val info = pm.getServiceInfo(ComponentName(context, AetherShieldVpnService::class.java), 0)
        assertFalse("only the system may bind a VPN service", info.exported)
        assertTrue(info.permission == android.Manifest.permission.BIND_VPN_SERVICE)
    }

    @Test
    fun theWidgetReceiverCannotBeDrivenByOtherApps() {
        val info = pm.getReceiverInfo(ComponentName(context, VpnWidgetProvider::class.java), 0)
        assertFalse("the toggle receiver must stay internal", info.exported)
    }

    @Test
    fun theQuickSettingsTileIsPublished() {
        val info = pm.getServiceInfo(ComponentName(context, VpnTileService::class.java), 0)
        assertTrue(info.permission == android.Manifest.permission.BIND_QUICK_SETTINGS_TILE)
    }
}

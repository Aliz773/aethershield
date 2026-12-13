package com.aethershield.data

import android.content.Context
import androidx.core.content.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aethershield.core.FirstInstallDefaults
import com.aethershield.core.IpVersion
import com.aethershield.core.MasqueSni
import com.aethershield.core.Nat64Setting
import com.aethershield.core.NoizeProfile
import com.aethershield.core.PsiphonCountries
import com.aethershield.core.ScanMode
import com.aethershield.core.ThemeMode
import com.aethershield.core.Transport
import com.aethershield.core.TunnelMode
import com.aethershield.core.VpnSettings
import com.aethershield.core.ZeroTrustAuth
import com.aethershield.core.ZeroTrustSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {
    private val modeKey = stringPreferencesKey("mode")
    private val transportKey = stringPreferencesKey("transport")
    private val scanKey = stringPreferencesKey("scan")
    private val noizeKey = stringPreferencesKey("noize")
    private val ipKey = stringPreferencesKey("ip")
    private val regionKey = stringPreferencesKey("psiphon_region")
    private val handshakeViaKey = stringPreferencesKey("handshake_via")
    private val nat64Key = stringPreferencesKey("nat64")
    private val masqueSniKey = stringPreferencesKey("masque_sni")
    private val zeroTrustTeamKey = stringPreferencesKey("zerotrust_team")
    private val zeroTrustAuthKey = stringPreferencesKey("zerotrust_auth")
    private val zeroTrustClientIdKey = stringPreferencesKey("zerotrust_client_id")
    private val zeroTrustClientSecretKey = stringPreferencesKey("zerotrust_client_secret")
    private val zeroTrustAccessTokenKey = stringPreferencesKey("zerotrust_access_token")
    private val zeroTrustGatewayKey = booleanPreferencesKey("zerotrust_gateway")
    private val themeKey = stringPreferencesKey("theme")
    private val sharingPasswordKey = booleanPreferencesKey("sharing_password")
    private val bypassPackagesKey = stringSetPreferencesKey("bypass_packages")

    /**
     * Decided once, before the first read: a fresh install gets the Aether 2.5.0 defaults,
     * while an installation that existed before this version keeps the old effective values
     * even when it never wrote a key. The marker lives in SharedPreferences because it must be
     * readable synchronously, before DataStore emits.
     */
    private val installPrefs = context.getSharedPreferences(INSTALL_PREFS, Context.MODE_PRIVATE)
    private val firstInstall: Boolean = detectFirstInstall()
    private val defaults: VpnSettings =
        if (firstInstall) FirstInstallDefaults.settings else VpnSettings()

    /** Follows the phone unless the user picked one of the three explicit looks. */
    val themeMode: Flow<ThemeMode> = context.dataStore.data.map {
        it[themeKey].toEnumOr(ThemeMode.SYSTEM)
    }

    /**
     * Protects the SOCKS5 listener only. The HTTP listener never asks for a password because
     * Android's whole-device Wi-Fi proxy cannot send one; the sharing screen says so.
     */
    val sharingPasswordRequired: Flow<Boolean> = context.dataStore.data.map {
        it[sharingPasswordKey] ?: false
    }

    /**
     * Android packages that must reach the network directly while the VPN is on. The VpnService
     * passes them to [android.net.VpnService.Builder.addDisallowedApplication]; an empty set
     * means every app follows the tunnel.
     */
    val bypassPackages: Flow<Set<String>> = context.dataStore.data.map {
        it[bypassPackagesKey].orEmpty()
    }

    val settings: Flow<VpnSettings> = context.dataStore.data.map { p ->
        VpnSettings(
            mode = p[modeKey].toEnumOr(defaults.mode),
            transport = p[transportKey].toEnumOr(defaults.transport),
            scan = p[scanKey].toEnumOr(defaults.scan),
            noize = p[noizeKey].toEnumOr(defaults.noize),
            ip = p[ipKey].toEnumOr(defaults.ip),
            psiphonRegion = p[regionKey]?.takeIf { it.length == 2 }?.uppercase()
                ?: defaults.psiphonRegion,
            handshakeVia = p[handshakeViaKey]
                ?.takeIf { PsiphonCountries.supports(it) }
                ?.uppercase()
                ?: defaults.handshakeVia,
            nat64 = p[nat64Key].toEnumOr(defaults.nat64),
            masqueSni = p[masqueSniKey] ?: defaults.masqueSni,
            zeroTrust = ZeroTrustSettings(
                team = p[zeroTrustTeamKey] ?: defaults.zeroTrust.team,
                auth = p[zeroTrustAuthKey].toEnumOr(defaults.zeroTrust.auth),
                clientId = p[zeroTrustClientIdKey] ?: defaults.zeroTrust.clientId,
                clientSecret = p[zeroTrustClientSecretKey] ?: defaults.zeroTrust.clientSecret,
                accessToken = p[zeroTrustAccessTokenKey] ?: defaults.zeroTrust.accessToken,
                gateway = p[zeroTrustGatewayKey] ?: defaults.zeroTrust.gateway,
            ),
        )
    }

    /**
     * Writes the first-install defaults once, but never over a key the user (or a quick first
     * interaction) already set. Existing installations only get the marker, not new values.
     */
    suspend fun seedInitialDefaults() {
        if (installPrefs.getBoolean(KEY_SEEDED, false)) return
        if (firstInstall) {
            val d = FirstInstallDefaults.settings
            context.dataStore.edit { p ->
                if (p[modeKey] == null) p[modeKey] = d.mode.name
                if (p[transportKey] == null) p[transportKey] = d.transport.name
                if (p[scanKey] == null) p[scanKey] = d.scan.name
                if (p[noizeKey] == null) p[noizeKey] = d.noize.name
                if (p[ipKey] == null) p[ipKey] = d.ip.name
                if (p[regionKey] == null) {
                    d.psiphonRegion?.let { p[regionKey] = it }
                }
            }
        }
        installPrefs.edit { putBoolean(KEY_SEEDED, true) }
    }

    /** Switching to a non-MASQUE mode no longer throws the transport choice away. */
    suspend fun setMode(mode: TunnelMode) {
        context.dataStore.edit { it[modeKey] = mode.name }
    }

    suspend fun setTransport(transport: Transport) {
        context.dataStore.edit { it[transportKey] = transport.name }
    }

    suspend fun setScan(scan: ScanMode) {
        context.dataStore.edit { it[scanKey] = scan.name }
    }

    suspend fun setNoize(noize: NoizeProfile) {
        context.dataStore.edit { it[noizeKey] = noize.name }
    }

    suspend fun setIpVersion(ip: IpVersion) {
        context.dataStore.edit { it[ipKey] = ip.name }
    }

    /** Null means "let Psiphon pick", which is the default and the safest on a bad network. */
    suspend fun setPsiphonRegion(region: String?) {
        context.dataStore.edit {
            if (region == null) it.remove(regionKey) else it[regionKey] = region.uppercase()
        }
    }

    /** Null turns the foreign HTTP/3 handshake off. */
    suspend fun setHandshakeVia(country: String?) {
        context.dataStore.edit {
            if (country == null) {
                it.remove(handshakeViaKey)
            } else {
                it[handshakeViaKey] = country.uppercase()
            }
        }
    }

    suspend fun setNat64(value: Nat64Setting) {
        context.dataStore.edit { it[nat64Key] = value.name }
    }

    /** Blank or "auto" removes the override and restores the core's rotating names. */
    suspend fun setMasqueSni(value: String?) {
        val normalized = MasqueSni.normalize(value)
        context.dataStore.edit {
            if (normalized == null) it.remove(masqueSniKey) else it[masqueSniKey] = normalized
        }
    }

    /**
     * Writes the team configuration in one transaction, so a failure cannot leave a team with
     * half of its credentials. Secrets live in app-private DataStore; they are never put in
     * argv or logs, and Android backup is disabled for the whole app.
     */
    suspend fun setZeroTrust(value: ZeroTrustSettings) {
        val team = value.normalizedTeam
        val enabled = team != null
        context.dataStore.edit {
            if (!enabled) {
                it.remove(zeroTrustTeamKey)
                it.remove(zeroTrustAuthKey)
                it.remove(zeroTrustClientIdKey)
                it.remove(zeroTrustClientSecretKey)
                it.remove(zeroTrustAccessTokenKey)
                it.remove(zeroTrustGatewayKey)
            } else {
                it[zeroTrustTeamKey] = team
                it[zeroTrustAuthKey] = value.auth.name
                // Keep only the secret the chosen sign-in actually uses: a token left over
                // from a previous method must not stay on disk unread.
                when (value.auth) {
                    ZeroTrustAuth.SERVICE_TOKEN -> {
                        value.clientId?.trim()?.takeIf(String::isNotEmpty)?.let { v ->
                            it[zeroTrustClientIdKey] = v
                        } ?: it.remove(zeroTrustClientIdKey)
                        value.clientSecret?.trim()?.takeIf(String::isNotEmpty)?.let { v ->
                            it[zeroTrustClientSecretKey] = v
                        } ?: it.remove(zeroTrustClientSecretKey)
                        it.remove(zeroTrustAccessTokenKey)
                    }
                    ZeroTrustAuth.ACCESS_TOKEN -> {
                        value.accessToken?.trim()?.takeIf(String::isNotEmpty)?.let { v ->
                            it[zeroTrustAccessTokenKey] = v
                        } ?: it.remove(zeroTrustAccessTokenKey)
                        it.remove(zeroTrustClientIdKey)
                        it.remove(zeroTrustClientSecretKey)
                    }
                    ZeroTrustAuth.NONE -> {
                        it.remove(zeroTrustClientIdKey)
                        it.remove(zeroTrustClientSecretKey)
                        it.remove(zeroTrustAccessTokenKey)
                    }
                }
                it[zeroTrustGatewayKey] = value.gateway
            }
        }
    }

    suspend fun setTheme(mode: ThemeMode) {
        context.dataStore.edit { it[themeKey] = mode.name }
    }

    suspend fun setSharingPasswordRequired(required: Boolean) {
        context.dataStore.edit { it[sharingPasswordKey] = required }
    }

    suspend fun setBypassPackages(packages: Set<String>) {
        context.dataStore.edit { it[bypassPackagesKey] = packages }
    }

    /** A stored value can be stale (an enum renamed between versions); fall back quietly. */
    private inline fun <reified T : Enum<T>> String?.toEnumOr(fallback: T): T =
        this?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: fallback

    /**
     * A package installed for the first time has equal install and update timestamps; an
     * upgrade moves only the update timestamp. That is the reliable signal, because DataStore's
     * file does not exist for an old installation whose user never changed a setting either.
     * The answer is persisted so a later upgrade cannot reclassify this installation.
     */
    private fun detectFirstInstall(): Boolean {
        if (installPrefs.contains(KEY_FRESH)) {
            return installPrefs.getBoolean(KEY_FRESH, false)
        }
        val info = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val fresh = info != null &&
            info.firstInstallTime == info.lastUpdateTime &&
            !File(context.filesDir, "datastore/settings.preferences_pb").exists()
        installPrefs.edit { putBoolean(KEY_FRESH, fresh) }
        return fresh
    }

    private companion object {
        const val INSTALL_PREFS = "aethershield_install"
        const val KEY_FRESH = "fresh_install"
        const val KEY_SEEDED = "defaults_seeded"
    }
}

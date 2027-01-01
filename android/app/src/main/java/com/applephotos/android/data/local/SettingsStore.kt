package com.applephotos.android.data.local

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.applephotos.android.data.network.CertificatePinVerifier
import com.applephotos.android.model.GridDensity
import com.applephotos.android.model.SortDirection
import com.applephotos.android.model.ThemePreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class AppSettings(
    val serverName: String = "",
    val libraryId: String = "",
    val lanHost: String = "",
    val tailscaleHost: String = "",
    val preferTailscale: Boolean = false,
    val port: Int = 8765,
    val bearerToken: String = "",
    val certFingerprint: String = "",
    val syncToken: String = "",
    val lastSyncedAtMs: Long = 0L,
    val sortDirection: SortDirection = SortDirection.NEWEST_TOP,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val squareGrid: Boolean = true,
    val gridDensity: GridDensity = GridDensity.ALL,
    val includeAllLocalFolders: Boolean = false,
    val recentSearches: List<String> = emptyList()
) {
    val isPaired: Boolean
        get() = bearerToken.isNotBlank() && activeHost.isNotBlank()

    val hasPinnedCertificate: Boolean
        get() = certFingerprint.length == 64

    val activeHost: String
        get() = if (preferTailscale && tailscaleHost.isNotBlank()) {
            tailscaleHost
        } else if (lanHost.isNotBlank()) {
            lanHost
        } else {
            tailscaleHost
        }

    val fallbackHost: String?
        get() = if (preferTailscale && lanHost.isNotBlank()) {
            lanHost
        } else if (!preferTailscale && tailscaleHost.isNotBlank()) {
            tailscaleHost
        } else {
            null
        }
}

class SettingsStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("mac_photos_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /**
     * Stable per-device identifier (persists across unpair/re-pair and reinstalls on the same signing key)
     * so the Mac server updates the existing device entry instead of creating duplicates.
     */
    fun getOrCreateDeviceId(): String {
        val androidId = runCatching {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()?.trim()
        if (!androidId.isNullOrBlank() && androidId != "9774d56d682e549c") {
            return "android-$androidId"
        }
        val stored = prefs.getString("stable_device_id", null)
        if (!stored.isNullOrBlank()) return stored
        val generated = "android-${UUID.randomUUID()}"
        prefs.edit().putString("stable_device_id", generated).apply()
        return generated
    }

    private fun load(): AppSettings {
        val sortName = prefs.getString("sort_direction", SortDirection.NEWEST_TOP.name) ?: SortDirection.NEWEST_TOP.name
        val themeName = prefs.getString("theme_pref", ThemePreference.SYSTEM.name) ?: ThemePreference.SYSTEM.name
        val densityName = prefs.getString("grid_density", GridDensity.ALL.name) ?: GridDensity.ALL.name
        val searchesRaw = prefs.getString("recent_searches", "") ?: ""

        return AppSettings(
            serverName = prefs.getString("server_name", "") ?: "",
            libraryId = prefs.getString("library_id", "") ?: "",
            lanHost = prefs.getString("lan_host", "") ?: "",
            tailscaleHost = prefs.getString("tailscale_host", "") ?: "",
            preferTailscale = prefs.getBoolean("prefer_tailscale", false),
            port = prefs.getInt("port", 8765),
            bearerToken = prefs.getString("bearer_token", "") ?: "",
            certFingerprint = CertificatePinVerifier.normalizeFingerprint(prefs.getString("cert_fingerprint", "")),
            syncToken = prefs.getString("sync_token", "") ?: "",
            lastSyncedAtMs = prefs.getLong("last_synced_at_ms", 0L),
            sortDirection = runCatching { SortDirection.valueOf(sortName) }.getOrDefault(SortDirection.NEWEST_TOP),
            themePreference = runCatching { ThemePreference.valueOf(themeName) }.getOrDefault(ThemePreference.SYSTEM),
            squareGrid = prefs.getBoolean("square_grid", true),
            gridDensity = runCatching { GridDensity.valueOf(densityName) }.getOrDefault(GridDensity.ALL),
            includeAllLocalFolders = prefs.getBoolean("include_all_local_folders", false),
            recentSearches = searchesRaw.split('\n').filter { it.isNotBlank() }
        )
    }

    fun savePairing(
        serverName: String,
        lanHost: String,
        tailscaleHost: String?,
        port: Int,
        token: String,
        libraryId: String = "",
        certFingerprint: String = ""
    ) {
        prefs.edit()
            .putString("server_name", serverName)
            .putString("library_id", libraryId.trim())
            .putString("lan_host", lanHost.trim())
            .putString("tailscale_host", (tailscaleHost ?: "").trim())
            .putInt("port", port)
            .putString("bearer_token", token)
            .putString("cert_fingerprint", CertificatePinVerifier.normalizeFingerprint(certFingerprint))
            .putString("sync_token", "")
            .putLong("last_synced_at_ms", 0L)
            .apply()
        _settings.value = load()
    }

    fun unpair() {
        prefs.edit()
            .remove("bearer_token")
            .remove("cert_fingerprint")
            .remove("sync_token")
            .remove("library_id")
            .remove("last_synced_at_ms")
            .apply()
        _settings.value = load()
    }

    fun updateSyncToken(token: String) {
        prefs.edit().putString("sync_token", token).apply()
        _settings.value = load()
    }

    fun updateLastSyncedAt(epochMs: Long) {
        prefs.edit().putLong("last_synced_at_ms", epochMs).apply()
        _settings.value = load()
    }

    fun setPreferTailscale(prefer: Boolean) {
        if (_settings.value.preferTailscale == prefer) return
        prefs.edit().putBoolean("prefer_tailscale", prefer).apply()
        _settings.value = load()
    }

    fun updateLanHost(host: String) {
        val clean = host.trim()
        if (clean.isBlank() || clean == _settings.value.lanHost) return
        prefs.edit().putString("lan_host", clean).apply()
        _settings.value = load()
    }

    fun updateTailscaleHost(host: String) {
        val clean = host.trim()
        if (clean == _settings.value.tailscaleHost) return
        prefs.edit().putString("tailscale_host", clean).apply()
        _settings.value = load()
    }

    fun syncServerMetadata(
        serverName: String? = null,
        libraryId: String? = null,
        lanHost: String? = null,
        tailscaleHost: String? = null
    ) {
        val cur = _settings.value
        val editor = prefs.edit()
        var changed = false
        if (!serverName.isNullOrBlank() && serverName != cur.serverName) {
            editor.putString("server_name", serverName.trim())
            changed = true
        }
        if (!libraryId.isNullOrBlank() && libraryId != cur.libraryId) {
            editor.putString("library_id", libraryId.trim())
            changed = true
        }
        if (!lanHost.isNullOrBlank() && lanHost != "127.0.0.1" && lanHost != cur.lanHost) {
            editor.putString("lan_host", lanHost.trim())
            changed = true
        }
        if (!tailscaleHost.isNullOrBlank() && tailscaleHost != cur.tailscaleHost) {
            editor.putString("tailscale_host", tailscaleHost.trim())
            changed = true
        }
        if (changed) {
            editor.apply()
            _settings.value = load()
        }
    }

    fun setSortDirection(direction: SortDirection) {
        prefs.edit().putString("sort_direction", direction.name).apply()
        _settings.value = load()
    }

    fun setThemePreference(pref: ThemePreference) {
        prefs.edit().putString("theme_pref", pref.name).apply()
        _settings.value = load()
    }

    fun setSquareGrid(square: Boolean) {
        prefs.edit().putBoolean("square_grid", square).apply()
        _settings.value = load()
    }

    fun setGridDensity(density: GridDensity) {
        prefs.edit().putString("grid_density", density.name).apply()
        _settings.value = load()
    }

    fun setIncludeAllLocalFolders(includeAll: Boolean) {
        prefs.edit().putBoolean("include_all_local_folders", includeAll).apply()
        _settings.value = load()
    }

    fun addRecentSearch(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        val updated = (listOf(clean) + _settings.value.recentSearches.filterNot { it.equals(clean, ignoreCase = true) })
            .take(10)
        prefs.edit().putString("recent_searches", updated.joinToString("\n")).apply()
        _settings.value = load()
    }

    fun clearRecentSearches() {
        prefs.edit().remove("recent_searches").apply()
        _settings.value = load()
    }
}

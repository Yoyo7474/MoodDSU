package com.mooddsu.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mooddsu.app.data.model.DsuProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.moodDsuDataStore: DataStore<Preferences> by preferencesDataStore(name = "mooddsu_settings")

data class UserSettings(
    val defaultUserdataSizeGb: Int = DsuProfile.DEFAULT_USERDATA_SIZE_GB,
    val zstdCompressionLevel: Int = 3,
    val autoCompressInactive: Boolean = false,
    val githubPat: String = "",
    val stickyModeEnabled: Boolean = false,
    val filterArm64AbOnly: Boolean = true,
    val matchMyDeviceOnly: Boolean = true,
    val excludeVndkLite: Boolean = true,
    val preferExt4Only: Boolean = false,
    val lastInstalledProfileId: String = "",
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val DEFAULT_USERDATA_GB = intPreferencesKey("default_userdata_gb")
        val ZSTD_LEVEL = intPreferencesKey("zstd_compression_level")
        val AUTO_COMPRESS = booleanPreferencesKey("auto_compress_inactive")
        val GITHUB_PAT = stringPreferencesKey("github_pat")
        val STICKY_MODE = booleanPreferencesKey("sticky_mode_enabled")
        val FILTER_ARM64_AB = booleanPreferencesKey("filter_arm64_ab_only")
        val MATCH_MY_DEVICE = booleanPreferencesKey("match_my_device_only")
        val EXCLUDE_VNDKLITE = booleanPreferencesKey("exclude_vndklite")
        val PREFER_EXT4 = booleanPreferencesKey("prefer_ext4_only")
        val LAST_INSTALLED_PROFILE_ID = stringPreferencesKey("last_installed_profile_id")
    }

    val settingsFlow: Flow<UserSettings> = context.moodDsuDataStore.data.map { prefs ->
        UserSettings(
            defaultUserdataSizeGb = (prefs[Keys.DEFAULT_USERDATA_GB] ?: DsuProfile.DEFAULT_USERDATA_SIZE_GB)
                .coerceIn(4, 128),
            zstdCompressionLevel = (prefs[Keys.ZSTD_LEVEL] ?: 3).coerceIn(1, 9),
            autoCompressInactive = prefs[Keys.AUTO_COMPRESS] ?: false,
            githubPat = prefs[Keys.GITHUB_PAT] ?: "",
            stickyModeEnabled = prefs[Keys.STICKY_MODE] ?: false,
            filterArm64AbOnly = prefs[Keys.FILTER_ARM64_AB] ?: true,
            matchMyDeviceOnly = prefs[Keys.MATCH_MY_DEVICE] ?: true,
            excludeVndkLite = prefs[Keys.EXCLUDE_VNDKLITE] ?: true,
            preferExt4Only = prefs[Keys.PREFER_EXT4] ?: false,
            lastInstalledProfileId = prefs[Keys.LAST_INSTALLED_PROFILE_ID] ?: "",
        )
    }

    suspend fun current(): UserSettings = settingsFlow.first()

    suspend fun setDefaultUserdataSizeGb(sizeGb: Int) {
        context.moodDsuDataStore.edit { it[Keys.DEFAULT_USERDATA_GB] = sizeGb.coerceIn(4, 128) }
    }

    suspend fun setZstdCompressionLevel(level: Int) {
        context.moodDsuDataStore.edit { it[Keys.ZSTD_LEVEL] = level.coerceIn(1, 9) }
    }

    suspend fun setAutoCompressInactive(enabled: Boolean) {
        context.moodDsuDataStore.edit { it[Keys.AUTO_COMPRESS] = enabled }
    }

    suspend fun setGithubPat(token: String) {
        context.moodDsuDataStore.edit { it[Keys.GITHUB_PAT] = token.trim() }
    }

    suspend fun setStickyModeEnabled(enabled: Boolean) {
        context.moodDsuDataStore.edit { it[Keys.STICKY_MODE] = enabled }
    }

    suspend fun setFilterArm64AbOnly(enabled: Boolean) {
        context.moodDsuDataStore.edit { it[Keys.FILTER_ARM64_AB] = enabled }
    }

    suspend fun setMatchMyDeviceOnly(enabled: Boolean) {
        context.moodDsuDataStore.edit { it[Keys.MATCH_MY_DEVICE] = enabled }
    }

    suspend fun setExcludeVndkLite(enabled: Boolean) {
        context.moodDsuDataStore.edit { it[Keys.EXCLUDE_VNDKLITE] = enabled }
    }

    suspend fun setPreferExt4Only(enabled: Boolean) {
        context.moodDsuDataStore.edit { it[Keys.PREFER_EXT4] = enabled }
    }

    suspend fun setLastInstalledProfileId(profileId: String) {
        context.moodDsuDataStore.edit { it[Keys.LAST_INSTALLED_PROFILE_ID] = profileId }
    }
}

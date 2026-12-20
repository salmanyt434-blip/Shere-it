package com.example.data.preferences

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "beamdrop_prefs")

enum class DeviceVisibility {
    ONLY_WHILE_RECEIVING,
    EVERYONE_NEARBY
}

data class UserPreferences(
    val profileCompleted: Boolean = false,
    val deviceName: String = defaultLocalDeviceName(),
    val avatarId: Int = 0,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val receiveFolderUri: String? = null,
    val receiveFolderLabel: String = "Downloads/BeamDrop",
    val deviceVisibility: DeviceVisibility = DeviceVisibility.ONLY_WHILE_RECEIVING,
    val notificationsEnabled: Boolean = true,
    val isAdFree: Boolean = false
) {
    companion object {
        fun defaultLocalDeviceName(): String {
            val model = Build.MODEL?.trim().orEmpty()
            return if (model.isNotEmpty() && model.length <= 24) {
                model
            } else {
                "Android Phone"
            }
        }
    }
}

class PreferencesRepository(private val context: Context) {
    private object Keys {
        val PROFILE_COMPLETED = booleanPreferencesKey("profile_completed")
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val AVATAR_ID = intPreferencesKey("avatar_id")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val RECEIVE_FOLDER_URI = stringPreferencesKey("receive_folder_uri")
        val RECEIVE_FOLDER_LABEL = stringPreferencesKey("receive_folder_label")
        val DEVICE_VISIBILITY = stringPreferencesKey("device_visibility")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val IS_AD_FREE = booleanPreferencesKey("is_ad_free")
    }

    val preferencesFlow: Flow<UserPreferences> = context.dataStore.data.map { prefs ->
        val savedName = prefs[Keys.DEVICE_NAME]?.trim().orEmpty()
        UserPreferences(
            profileCompleted = prefs[Keys.PROFILE_COMPLETED] ?: false,
            deviceName = savedName.ifBlank { UserPreferences.defaultLocalDeviceName() },
            avatarId = prefs[Keys.AVATAR_ID] ?: 0,
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM),
            receiveFolderUri = prefs[Keys.RECEIVE_FOLDER_URI],
            receiveFolderLabel = prefs[Keys.RECEIVE_FOLDER_LABEL] ?: "Downloads/BeamDrop",
            deviceVisibility = runCatching {
                DeviceVisibility.valueOf(
                    prefs[Keys.DEVICE_VISIBILITY] ?: DeviceVisibility.ONLY_WHILE_RECEIVING.name
                )
            }.getOrDefault(DeviceVisibility.ONLY_WHILE_RECEIVING),
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            isAdFree = prefs[Keys.IS_AD_FREE] ?: false
        )
    }

    suspend fun saveProfile(name: String, avatarId: Int) {
        val sanitized = name.trim().take(32).ifBlank { UserPreferences.defaultLocalDeviceName() }
        context.dataStore.edit { prefs ->
            prefs[Keys.DEVICE_NAME] = sanitized
            prefs[Keys.AVATAR_ID] = avatarId.coerceIn(0, 9)
            prefs[Keys.PROFILE_COMPLETED] = true
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { prefs -> prefs[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setReceiveFolder(uriString: String?, label: String) {
        context.dataStore.edit { prefs ->
            if (uriString.isNullOrBlank()) {
                prefs.remove(Keys.RECEIVE_FOLDER_URI)
                prefs[Keys.RECEIVE_FOLDER_LABEL] = "Downloads/BeamDrop"
            } else {
                prefs[Keys.RECEIVE_FOLDER_URI] = uriString
                prefs[Keys.RECEIVE_FOLDER_LABEL] = label
            }
        }
    }

    suspend fun setDeviceVisibility(visibility: DeviceVisibility) {
        context.dataStore.edit { prefs -> prefs[Keys.DEVICE_VISIBILITY] = visibility.name }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.NOTIFICATIONS_ENABLED] = enabled }
    }

    /**
     * Only called by BillingManager after Google Play Billing verifies a real purchase.
     */
    suspend fun setAdFreeVerified(isAdFree: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.IS_AD_FREE] = isAdFree }
    }
}

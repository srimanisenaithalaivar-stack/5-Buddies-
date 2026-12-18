package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "buddies_prefs")

data class UserPreferences(
    val themePreference: ThemePreference = ThemePreference.DARK,
    val autoCleanCacheDays: Int = 14,
    val autoDownloadImages: Boolean = true,
    val autoDownloadVoice: Boolean = true,
    val autoDownloadDocs: Boolean = false,
    val showNotificationPreview: Boolean = true,
    val notificationsMuted: Boolean = false,
    val chatClearedBeforeMs: Long = 0L,
    val sessionEpoch: Long = 1L,
    val cachedEpochKeyBase64: String = "",
    val cachedEpochNumber: Long = 0L
)

class PreferencesStore(private val context: Context) {

    private object Keys {
        val THEME = stringPreferencesKey("theme_preference")
        val AUTO_CLEAN_DAYS = intPreferencesKey("auto_clean_days")
        val AUTO_DL_IMAGES = booleanPreferencesKey("auto_dl_images")
        val AUTO_DL_VOICE = booleanPreferencesKey("auto_dl_voice")
        val AUTO_DL_DOCS = booleanPreferencesKey("auto_dl_docs")
        val NOTIF_PREVIEW = booleanPreferencesKey("notif_preview")
        val NOTIF_MUTED = booleanPreferencesKey("notif_muted")
        val CHAT_CLEARED_BEFORE = longPreferencesKey("chat_cleared_before_ms")
        val SESSION_EPOCH = longPreferencesKey("session_epoch")
        val CACHED_EPOCH_KEY = stringPreferencesKey("cached_epoch_key")
        val CACHED_EPOCH_NUM = longPreferencesKey("cached_epoch_num")
    }

    val preferences: Flow<UserPreferences> = context.dataStore.data.map { prefs ->
        val theme = ThemePreference.entries.firstOrNull {
            it.name == prefs[Keys.THEME]
        } ?: ThemePreference.DARK
        UserPreferences(
            themePreference = theme,
            autoCleanCacheDays = prefs[Keys.AUTO_CLEAN_DAYS] ?: 14,
            autoDownloadImages = prefs[Keys.AUTO_DL_IMAGES] ?: true,
            autoDownloadVoice = prefs[Keys.AUTO_DL_VOICE] ?: true,
            autoDownloadDocs = prefs[Keys.AUTO_DL_DOCS] ?: false,
            showNotificationPreview = prefs[Keys.NOTIF_PREVIEW] ?: true,
            notificationsMuted = prefs[Keys.NOTIF_MUTED] ?: false,
            chatClearedBeforeMs = prefs[Keys.CHAT_CLEARED_BEFORE] ?: 0L,
            sessionEpoch = prefs[Keys.SESSION_EPOCH] ?: 1L,
            cachedEpochKeyBase64 = prefs[Keys.CACHED_EPOCH_KEY] ?: "",
            cachedEpochNumber = prefs[Keys.CACHED_EPOCH_NUM] ?: 0L
        )
    }

    suspend fun setTheme(theme: ThemePreference) {
        context.dataStore.edit { it[Keys.THEME] = theme.name }
    }

    suspend fun setAutoCleanDays(days: Int) {
        context.dataStore.edit { it[Keys.AUTO_CLEAN_DAYS] = days }
    }

    suspend fun setAutoDownloadImages(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_DL_IMAGES] = enabled }
    }

    suspend fun setAutoDownloadVoice(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_DL_VOICE] = enabled }
    }

    suspend fun setAutoDownloadDocs(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_DL_DOCS] = enabled }
    }

    suspend fun setNotificationPreview(enabled: Boolean) {
        context.dataStore.edit { it[Keys.NOTIF_PREVIEW] = enabled }
    }

    suspend fun setNotificationsMuted(muted: Boolean) {
        context.dataStore.edit { it[Keys.NOTIF_MUTED] = muted }
    }

    suspend fun setChatClearedBefore(timestampMs: Long) {
        context.dataStore.edit { it[Keys.CHAT_CLEARED_BEFORE] = timestampMs }
    }

    suspend fun setSessionEpoch(epoch: Long) {
        context.dataStore.edit { it[Keys.SESSION_EPOCH] = epoch }
    }

    suspend fun saveCachedEpochKey(epoch: Long, keyBase64: String) {
        context.dataStore.edit {
            it[Keys.CACHED_EPOCH_NUM] = epoch
            it[Keys.CACHED_EPOCH_KEY] = keyBase64
        }
    }
}

package com.kakaomediabackup.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.kakaomediabackup.data.AppSettings
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.DuplicatePolicy
import com.kakaomediabackup.data.TempFileCleanupPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "kakao_backup_user_settings"
)

/**
 * 고령층 사용자 설정 및 접근성 명시적 동의 여부를 영구 보관하는 DataStore 리포지토리.
 */
class SettingsRepository(private val context: Context) {

    val settingsFlow: Flow<AppSettings> = context.appSettingsDataStore.data.map { prefs ->
        AppSettings(
            preferredBackupMode = prefs[KEY_BACKUP_MODE]
                ?.let { runCatching { BackupMode.valueOf(it) }.getOrNull() }
                ?: BackupMode.GOOGLE_PHOTOS_CLOUD,
            duplicatePolicy = prefs[KEY_DUPLICATE_POLICY]
                ?.let { runCatching { DuplicatePolicy.valueOf(it) }.getOrNull() }
                ?: DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK,
            wifiOnlyUpload = prefs[KEY_WIFI_ONLY] ?: false,
            tempCleanupPolicy = prefs[KEY_TEMP_CLEANUP]
                ?.let { runCatching { TempFileCleanupPolicy.valueOf(it) }.getOrNull() }
                ?: TempFileCleanupPolicy.IMMEDIATE_AFTER_VERIFIED_SUCCESS,
            accessibilityDisclosureAccepted = prefs[KEY_A11Y_DISCLOSURE_ACCEPTED] ?: false,
            maxShareBatchSize = (prefs[KEY_MAX_SHARE_BATCH] ?: 30).coerceIn(5, 100)
        )
    }

    suspend fun getCurrentSettings(): AppSettings = settingsFlow.first()

    suspend fun setPreferredBackupMode(mode: BackupMode) {
        context.appSettingsDataStore.edit { it[KEY_BACKUP_MODE] = mode.name }
    }

    suspend fun setDuplicatePolicy(policy: DuplicatePolicy) {
        context.appSettingsDataStore.edit { it[KEY_DUPLICATE_POLICY] = policy.name }
    }

    suspend fun setWifiOnlyUpload(wifiOnly: Boolean) {
        context.appSettingsDataStore.edit { it[KEY_WIFI_ONLY] = wifiOnly }
    }

    suspend fun setTempCleanupPolicy(policy: TempFileCleanupPolicy) {
        context.appSettingsDataStore.edit { it[KEY_TEMP_CLEANUP] = policy.name }
    }

    suspend fun setAccessibilityDisclosureAccepted(accepted: Boolean) {
        context.appSettingsDataStore.edit { it[KEY_A11Y_DISCLOSURE_ACCEPTED] = accepted }
    }

    /**
     * 카카오톡 실기기 자동화 도중 확인된 최대 선택 가능 개수를 동적으로 반영한다.
     */
    suspend fun updateDetectedMaxShareBatchSize(detectedLimit: Int) {
        val safeLimit = detectedLimit.coerceIn(5, 100)
        context.appSettingsDataStore.edit { it[KEY_MAX_SHARE_BATCH] = safeLimit }
    }

    companion object {
        private val KEY_BACKUP_MODE = stringPreferencesKey("preferred_backup_mode")
        private val KEY_DUPLICATE_POLICY = stringPreferencesKey("duplicate_policy")
        private val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only_upload")
        private val KEY_TEMP_CLEANUP = stringPreferencesKey("temp_cleanup_policy")
        private val KEY_A11Y_DISCLOSURE_ACCEPTED = booleanPreferencesKey("a11y_disclosure_accepted")
        private val KEY_MAX_SHARE_BATCH = intPreferencesKey("max_share_batch_size")
    }
}

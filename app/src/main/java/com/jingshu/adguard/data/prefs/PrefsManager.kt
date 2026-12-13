package com.jingshu.adguard.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.*

private val Context.dataStore by preferencesDataStore(name = "jingshu_prefs")

data class ProtectionSettings(val splashSkip: Boolean = true, val popupClose: Boolean = true) {
    val enabled: Boolean get() = splashSkip || popupClose
}

data class ServiceSettings(val protection: ProtectionSettings, val showToast: Boolean)

data class SettingsUiState(
    val protection: ProtectionSettings = ProtectionSettings(false, false),
    val showToast: Boolean = true,
    val readFailed: Boolean = false,
    val readRetriesExhausted: Boolean = false
)

class PrefsManager(context: Context) {
    companion object {
        val KEY_SPLASH_SKIP = booleanPreferencesKey("splash_skip")
        val KEY_POPUP_CLOSE = booleanPreferencesKey("popup_close")
        val KEY_SHOW_TOAST = booleanPreferencesKey("show_toast")
    }

    private val appContext = context.applicationContext ?: context
    private val readState = recoverPreferenceReads(appContext.dataStore.data)
    private val safeData = readState.map { it.value }
    val readFailed: Flow<Boolean> = readState.map { it.failed }.distinctUntilChanged()
    val readRetriesExhausted: Flow<Boolean> = readState.map { it.exhausted }.distinctUntilChanged()
    val protectionSettings: Flow<ProtectionSettings> = safeData.map(::protectionFrom).distinctUntilChanged()
    val splashSkip: Flow<Boolean> = protectionSettings.map { it.splashSkip }.distinctUntilChanged()
    val popupClose: Flow<Boolean> = protectionSettings.map { it.popupClose }.distinctUntilChanged()
    val showToast: Flow<Boolean> = safeData.map { it?.get(KEY_SHOW_TOAST) ?: true }.distinctUntilChanged()
    val serviceSettings: Flow<ServiceSettings?> = readState.map { s ->
        (if (s.failed) null else s.value)?.let { ServiceSettings(protectionFrom(it), it[KEY_SHOW_TOAST] ?: true) }
    }.distinctUntilChanged()
    val uiState: Flow<SettingsUiState> = readState.map { s ->
        SettingsUiState(protectionFrom(s.value), s.value?.get(KEY_SHOW_TOAST) ?: true, s.failed, s.exhausted)
    }.distinctUntilChanged()

    private fun protectionFrom(data: Preferences?): ProtectionSettings =
        if (data == null) ProtectionSettings(false, false)
        else ProtectionSettings(data[KEY_SPLASH_SKIP] ?: true, data[KEY_POPUP_CLOSE] ?: true)

    suspend fun setSplashSkip(enabled: Boolean) = setBool(KEY_SPLASH_SKIP, enabled)
    suspend fun setPopupClose(enabled: Boolean) = setBool(KEY_POPUP_CLOSE, enabled)
    suspend fun setShowToast(enabled: Boolean) = setBool(KEY_SHOW_TOAST, enabled)
    private suspend fun setBool(key: Preferences.Key<Boolean>, enabled: Boolean) { appContext.dataStore.edit { it[key] = enabled } }
}

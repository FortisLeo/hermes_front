package com.rishitgoklani.hermes_front_mobile.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.rishitgoklani.hermes_front_mobile.domain.DisplayQuality
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.SettingsRepository
import com.rishitgoklani.hermes_front_mobile.domain.remote.RemoteSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("settings")

class SettingsStore(private val context: Context) : SettingsRepository {
    private val url = stringPreferencesKey("base_url")
    private val key = stringPreferencesKey("api_key")
    private val bridge = stringPreferencesKey("bridge_token")
    private val relayOn = booleanPreferencesKey("relay_enabled")
    private val relayUrl = stringPreferencesKey("relay_url")
    private val privateCleartext = booleanPreferencesKey("allow_private_cleartext")
    override val remote: Flow<RemoteSettings> = context.store.data.map { RemoteSettings(it[relayOn] ?: false, it[relayUrl] ?: "", it[privateCleartext] ?: false) }
    override suspend fun saveRemote(settings: RemoteSettings) {
        context.store.edit { it[relayOn] = settings.relayEnabled; it[relayUrl] = settings.relayUrl.trim(); it[privateCleartext] = settings.allowPrivateCleartext }
    }
    override val bridgeToken: Flow<String> = context.store.data.map { it[bridge] ?: "" }
    override suspend fun saveBridgeToken(token: String) { context.store.edit { it[bridge] = token.trim() } }

    private val onboarding = booleanPreferencesKey("onboarding_done")
    private val quality = stringPreferencesKey("display_quality")
    override val onboardingDone: Flow<Boolean> = context.store.data.map { it[onboarding] ?: false }
    override suspend fun setOnboardingDone(done: Boolean) { context.store.edit { it[onboarding] = done } }
    override val displayQuality: Flow<DisplayQuality> = context.store.data.map { DisplayQuality.parse(it[quality]) }
    override suspend fun setDisplayQuality(quality: DisplayQuality) { context.store.edit { it[this.quality] = quality.name } }

    private val floating = booleanPreferencesKey("floating_avatar")
    override val floatingAvatar: Flow<Boolean> = context.store.data.map { it[floating] ?: true }
    override suspend fun setFloatingAvatar(on: Boolean) { context.store.edit { it[floating] = on } }

    override val config: Flow<HermesConfig> = context.store.data.map {
        val d = HermesConfig()
        d.copy(baseUrl = it[url] ?: d.baseUrl, apiKey = it[key] ?: d.apiKey, allowPrivateCleartext = it[privateCleartext] ?: false)
    }

    override suspend fun save(baseUrl: String, apiKey: String) {
        context.store.edit { it[url] = baseUrl.trim(); it[key] = apiKey.trim() }
    }
}

package com.rishitgoklani.hermes_front_mobile.domain

import kotlinx.coroutines.flow.Flow

/** Port: persisted Hermes connection settings and small app preferences. */
interface SettingsRepository {
    val config: Flow<HermesConfig>
    suspend fun save(baseUrl: String, apiKey: String)
    /** Connecting to a Hermes on another machine: the relay the phone dials out to. */
    val remote: Flow<com.rishitgoklani.hermes_front_mobile.domain.remote.RemoteSettings>
    suspend fun saveRemote(settings: com.rishitgoklani.hermes_front_mobile.domain.remote.RemoteSettings)
    val bridgeToken: Flow<String>
    suspend fun saveBridgeToken(token: String)
    /** True once the first-run introduction was finished or skipped. */
    val onboardingDone: Flow<Boolean>
    suspend fun setOnboardingDone(done: Boolean)
    /** Read later by the avatar renderer. */
    val displayQuality: Flow<DisplayQuality>
    suspend fun setDisplayQuality(quality: DisplayQuality)
    /** Show the avatar floating at the bottom right while the app is minimised (default on). */
    val floatingAvatar: Flow<Boolean>
    suspend fun setFloatingAvatar(on: Boolean)
}

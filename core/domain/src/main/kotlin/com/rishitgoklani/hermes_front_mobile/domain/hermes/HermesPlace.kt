package com.rishitgoklani.hermes_front_mobile.domain.hermes

import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.remote.TransportPolicy

/** Where the Hermes the app is configured for lives; what the model is told depends on it. */
enum class HermesPlace {
    SamePhone, Remote, NotSetUp;
    companion object {
        /** Without an API key nothing can be asked of Hermes, wherever the URL points. */
        fun of(config: HermesConfig): HermesPlace = when {
            config.apiKey.isBlank() || config.baseUrl.isBlank() -> NotSetUp
            TransportPolicy.isLoopbackUrl(config.baseUrl) -> SamePhone
            else -> Remote
        }
    }
}

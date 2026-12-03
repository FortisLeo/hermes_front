package com.rishitgoklani.hermes_front_mobile.domain.appstate

import com.rishitgoklani.hermes_front_mobile.domain.sense.MotionKind
import com.rishitgoklani.hermes_front_mobile.domain.sense.MotionLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How the phone has been moved lately, so the model can answer "did you feel that?" and react in conversation. */
class MotionStateProvider(
    private val log: MotionLog,
    private val reactionsOn: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) : AppStateProvider {
    override val section = "motion"

    override suspend fun snapshot() = buildJsonObject {
        put("accelerometer", log.sensors.accelerometer)
        put("gyroscope", log.sensors.gyroscope)
        put("avatar_reacts", reactionsOn())
        put("recent", buildJsonArray {
            log.recent().forEach { e -> add(buildJsonObject { put("movement", e.kind.name); put("seconds_ago", (clock() - e.atMs) / 1000) }) }
        })
    }

    /** Only movements worth a remark, and only fresh ones: a new session is not told about old shakes. */
    override val changes: Flow<String> = log.latest.mapNotNull { e ->
        if (e == null || clock() - e.atMs > FRESH_MS || !reactionsOn()) null else told[e.kind]
    }

    private companion object {
        const val FRESH_MS = 5_000L
        val told = mapOf(
            MotionKind.Shake to "The user just shook the phone, with you in it.",
            MotionKind.FreeFall to "The phone was just dropped or tossed.",
            MotionKind.FaceDown to "The phone was just turned face down.",
            MotionKind.FaceUp to "The phone was just turned face up again.",
            MotionKind.UpsideDown to "The phone is being held upside down.",
            MotionKind.Spin to "The user just spun the phone around.",
        )
    }
}

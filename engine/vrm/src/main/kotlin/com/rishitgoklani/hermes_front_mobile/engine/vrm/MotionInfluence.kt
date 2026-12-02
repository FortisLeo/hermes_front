package com.rishitgoklani.hermes_front_mobile.engine.vrm

/**
 * What the phone's movement does to the avatar: the body leans back toward upright, and hair and cloth swing toward world down
 * and lag behind jolts. Lean and push are in g, in screen coordinates (x right, y up, z toward the viewer).
 */
class MotionInfluence(val roll: Float, val pitch: Float, val forceX: Float, val forceY: Float, val forceZ: Float) {
    companion object {
        val None = MotionInfluence(0f, 0f, 0f, 0f, 0f)

        private const val ROLL_PER_G = 0.35f
        private const val ROLL_PER_JOLT = 0.12f
        private const val PITCH_PER_G = 0.2f
        private const val FORCE_PER_G = 0.9f
        private const val MAX_ANGLE = 0.3f
        private const val MAX_FORCE = 1.5f

        /** [facing] is +1 when the camera looks at the model from +z and -1 from -z, where screen right is model -x. */
        fun of(leanX: Float, leanY: Float, pushX: Float, pushY: Float, pushZ: Float, facing: Float = 1f): MotionInfluence {
            // leanX is the change of "up" in screen x: negative when the right side drops. World down then lies toward screen right.
            val roll = (-leanX * ROLL_PER_G - pushX * ROLL_PER_JOLT).coerceIn(-MAX_ANGLE, MAX_ANGLE)
            val pitch = (pushZ * PITCH_PER_G).coerceIn(-MAX_ANGLE, MAX_ANGLE)
            fun force(v: Float) = (v * FORCE_PER_G).coerceIn(-MAX_FORCE, MAX_FORCE)
            return MotionInfluence(roll * facing, pitch * facing, force(-leanX - pushX) * facing, force(-pushY), force(-pushZ) * facing)
        }
    }
}

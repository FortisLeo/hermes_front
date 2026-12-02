package com.rishitgoklani.hermes_front_mobile.engine.vrmgl

import android.opengl.GLES30
import com.rishitgoklani.hermes_front_mobile.engine.vrm.Pass

/**
 * How the renderer writes alpha. In the app's own (opaque) window alpha is ignored. In a see-through window (the floating avatar,
 * [EngineConfig.transparent]) the system composites the frame over other apps as premultiplied colour, so each pixel's alpha must
 * say exactly how much of the avatar is there: 1 on solid surfaces, the material's alpha on blended hair and cloth, 0 elsewhere.
 * Pure, so it is unit-tested; [GlModel] and [VrmGlView] apply it.
 */
internal object AlphaOutput {
    /** Shader flags for one draw. In transparent mode solid passes (opaque and alpha-tested) write alpha 1 whatever the texture's alpha is. */
    fun flags(base: Int, pass: Pass, transparent: Boolean): Int =
        if (transparent && (pass == Pass.OPAQUE || pass == Pass.MASK)) base or ShaderSources.FLAG_OPAQUE_OUT else base

    /**
     * Blend factors (srcRGB, dstRGB, srcAlpha, dstAlpha) of the blended pass. Colour is the usual "over" in both modes. In transparent
     * mode alpha accumulates as src + dst * (1 - src), which keeps the framebuffer premultiplied: no dark fringes around hair tips.
     */
    fun blendFactors(transparent: Boolean): IntArray =
        if (transparent) intArrayOf(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        else intArrayOf(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

    /** RGBA the frame is cleared to: the app's dark background, or nothing at all. */
    fun clearColor(transparent: Boolean, r: Float, g: Float, b: Float): FloatArray = if (transparent) floatArrayOf(0f, 0f, 0f, 0f) else floatArrayOf(r, g, b, 1f)

    /** EGL colour sizes (red, green, blue, alpha): an alpha channel only when the window is see-through. */
    fun eglColorBits(transparent: Boolean): IntArray = if (transparent) intArrayOf(8, 8, 8, 8) else intArrayOf(8, 8, 8, 0)
}

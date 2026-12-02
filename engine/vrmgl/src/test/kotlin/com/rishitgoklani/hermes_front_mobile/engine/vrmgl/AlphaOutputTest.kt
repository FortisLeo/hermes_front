package com.rishitgoklani.hermes_front_mobile.engine.vrmgl

import android.opengl.GLES30
import com.rishitgoklani.hermes_front_mobile.engine.vrm.Pass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaOutputTest {
    private val base = ShaderSources.FLAG_BASE_TEX or ShaderSources.FLAG_MASK

    @Test fun solidPassesWriteFullAlphaOnlyInTransparentMode() {
        assertEquals(base or ShaderSources.FLAG_OPAQUE_OUT, AlphaOutput.flags(base, Pass.OPAQUE, transparent = true))
        assertEquals(base or ShaderSources.FLAG_OPAQUE_OUT, AlphaOutput.flags(base, Pass.MASK, transparent = true))
        assertEquals(base, AlphaOutput.flags(base, Pass.OPAQUE, transparent = false))
        assertEquals(base, AlphaOutput.flags(base, Pass.MASK, transparent = false))
    }

    @Test fun blendedAndOutlinePassesKeepTheirAlpha() {
        assertEquals(base, AlphaOutput.flags(base, Pass.BLEND, transparent = true))
        assertEquals(base, AlphaOutput.flags(base, Pass.OUTLINE, transparent = true))
    }

    @Test fun opaqueOutVariantForcesAlphaOneAndIsADistinctProgram() {
        val f = ShaderSources.fragment(ShaderSources.FLAG_BASE_TEX or ShaderSources.FLAG_OPAQUE_OUT)
        assertTrue(f.contains("#define OPAQUE_OUT")); assertTrue(f.contains("o = vec4(col, 1.0);"))
        assertFalse(ShaderSources.fragment(ShaderSources.FLAG_BASE_TEX).contains("#define OPAQUE_OUT"))
        assertNotEquals(ShaderSources.variantKey(ShaderSources.FLAG_BASE_TEX, true, 40), ShaderSources.variantKey(ShaderSources.FLAG_BASE_TEX or ShaderSources.FLAG_OPAQUE_OUT, true, 40))
    }

    @Test fun outlinesIgnoreTheOpaqueFlagBecauseTheyAlreadyWriteAlphaOne() {
        assertEquals(ShaderSources.normalize(ShaderSources.FLAG_OUTLINE), ShaderSources.normalize(ShaderSources.FLAG_OUTLINE or ShaderSources.FLAG_OPAQUE_OUT))
        assertTrue(ShaderSources.fragment(ShaderSources.FLAG_OUTLINE).contains("o = vec4(uOutlineColor, 1.0);"))
    }

    @Test fun defaultPathKeepsTheClassicBlendAndTransparentModeAccumulatesPremultipliedAlpha() {
        assertArrayEquals(intArrayOf(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA), AlphaOutput.blendFactors(false))
        assertArrayEquals(intArrayOf(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA), AlphaOutput.blendFactors(true))
    }

    @Test fun premultipliedOverKeepsHairEdgesFreeOfDarkFringes() {
        // A 40 % hair pixel over nothing: colour must be c * a and alpha a, so the compositor shows exactly 40 % of the hair colour.
        val f = AlphaOutput.blendFactors(true); val c = 0.9f; val a = 0.4f
        fun factor(gl: Int, srcA: Float) = when (gl) { GLES30.GL_ONE -> 1f; GLES30.GL_SRC_ALPHA -> srcA; GLES30.GL_ONE_MINUS_SRC_ALPHA -> 1f - srcA; else -> error("unexpected $gl") }
        val dstC = 0f; val dstA = 0f
        val outC = c * factor(f[0], a) + dstC * factor(f[1], a); val outA = a * factor(f[2], a) + dstA * factor(f[3], a)
        assertEquals(c * a, outC, 1e-6f); assertEquals(a, outA, 1e-6f)
        // The same pixel over solid skin (alpha 1) stays fully opaque.
        assertEquals(1f, a * factor(f[2], a) + 1f * factor(f[3], a), 1e-6f)
    }

    @Test fun clearColourAndEglBits() {
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), AlphaOutput.clearColor(true, 0.1f, 0.2f, 0.3f), 0f)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f, 1f), AlphaOutput.clearColor(false, 0.1f, 0.2f, 0.3f), 0f)
        assertArrayEquals(intArrayOf(8, 8, 8, 8), AlphaOutput.eglColorBits(true)); assertArrayEquals(intArrayOf(8, 8, 8, 0), AlphaOutput.eglColorBits(false))
    }

    @Test fun transparentIsOffByDefault() { assertFalse(EngineConfig().transparent) }
}

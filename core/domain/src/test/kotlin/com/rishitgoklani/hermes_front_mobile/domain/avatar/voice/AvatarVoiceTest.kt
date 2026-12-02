package com.rishitgoklani.hermes_front_mobile.domain.avatar.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarVoiceTest {
    /** A VRM 0.x JSON shaped like a VRoid export: bones with real positions so the body measures work. */
    private fun vroid(prefix: String, title: String, extraNodes: List<String> = emptyList(), shoulder: Float = 0.2f, head: Float = 1.4f): String {
        val nodes = listOf("Root", "Hips", "Head", "LUpperArm", "RUpperArm", "LFoot") + extraNodes
        val nodeJson = nodes.mapIndexed { i, n ->
            val t = when (n) { "Head" -> "[0,$head,0]"; "LUpperArm" -> "[${shoulder / 2},0,0]"; "RUpperArm" -> "[${-shoulder / 2},0,0]"; else -> "[0,0,0]" }
            """{"name":"$n","translation":$t}"""
        }.joinToString(",")
        return """{"nodes":[$nodeJson],"meshes":[{"name":"Face"},{"name":"Body"},{"name":"Hair"}],"materials":[{"name":"${prefix}_000_00_Face_00_SKIN"},{"name":"${prefix}_000_00_EyeIris_00_EYE"}],
            "textures":[{},{},{},{}],"extensions":{"VRM":{"meta":{"title":"$title","author":"x"},"blendShapeMaster":{"blendShapeGroups":[{"name":"Joy"},{"name":"Angry"},{"name":"A"},{"name":"Blink"},{"name":"Sorrow"},{"name":"Fun"},{"name":"Surprised"}]},
            "humanoid":{"humanBones":[{"bone":"head","node":2},{"bone":"leftUpperArm","node":3},{"bone":"rightUpperArm","node":4},{"bone":"leftFoot","node":5}]}}}}"""
    }
    private fun lowPoly(title: String) = """{"nodes":[{"name":"Root"}],"meshes":[{"name":"mesh_char_024"}],"materials":[{"name":"mat_24"}],"textures":[{}],
        "extensions":{"VRM":{"meta":{"title":"$title","author":"Polygonal Mind"},"blendShapeMaster":{"blendShapeGroups":[{"name":"A"},{"name":"E"},{"name":"I"},{"name":"O"},{"name":"U"},{"name":"Blink"}]}}}}"""

    private fun guess(json: String?, name: String = "", author: String = "") = AvatarVoiceClassifier.classify(AvatarTraitReader.read(json, name, author))

    @Test fun aVRoidFemaleBaseBecomesAnAnimeGirl() = assertEquals(VoiceArchetype.AnimeGirl, guess(vroid("F00", ""), "Haruna").archetype)

    @Test fun aSkirtAndBustBonesMakeAnAnimeGirlEvenWithAnUnrelatedName() =
        assertEquals(VoiceArchetype.AnimeGirl, guess(vroid("N00", "Some model", listOf("J_Sec_L_SkirtSide0", "J_Sec_L_Bust1")), "Some model").archetype)

    @Test fun aFemaleGivenNameAloneIsEnough() = assertEquals(VoiceArchetype.AnimeGirl, guess(vroid("N00", "Fern VT model", shoulder = 0.3f), "Fern VT model").archetype)

    @Test fun aPercentEncodedJapaneseFileNameIsDecoded() = assertEquals(VoiceArchetype.AnimeGirl, guess(vroid("N00", "", shoulder = 0.3f), "%E3%81%84%E3%82%8D%E3%81%AFVer.2").archetype)

    @Test fun aLowPolyMascotGetsTheBigVoice() {
        assertEquals(VoiceArchetype.HeavyCharacter, guess(lowPoly("Cool Banana"), "CoolBanana").archetype)
        assertEquals(VoiceArchetype.HeavyCharacter, guess(lowPoly("Skull"), "Skull").archetype)
    }

    @Test fun aCreatureNameBeatsAHumanoidBody() {
        val g = guess(vroid("N00", "マッスル鳩 / Muscle Pigeon", listOf("Tail_01"), shoulder = 0.44f), "MusclePigeon")
        assertEquals(VoiceArchetype.HeavyCharacter, g.archetype)
    }

    @Test fun maleCuesMakeAMan() {
        assertEquals(VoiceArchetype.Man, guess(vroid("M00", "Hero"), "Hero").archetype)
        assertEquals(VoiceArchetype.Man, guess(vroid("N00", "Old Gentleman", listOf("Beard_01")), "Old Gentleman").archetype)
    }

    @Test fun robotsAndKidsAreRecognisedByName() {
        assertEquals(VoiceArchetype.Robot, guess(vroid("N00", "Mecha Bot"), "Mecha Bot").archetype)
        assertEquals(VoiceArchetype.Kid, guess(vroid("N00", "Chibi Friend"), "Chibi Friend").archetype)
    }

    @Test fun aDevilGirlWithAFemaleBodyStaysAGirl() =
        assertEquals(VoiceArchetype.AnimeGirl, guess(vroid("F00", "Devil girl", listOf("J_Sec_L_Bust1")), "Devil girl").archetype)

    @Test fun noCluesMeansTheSettingsVoice() {
        val g = guess("""{"nodes":[{"name":"a"}],"meshes":[{"name":"a"},{"name":"b"}],"textures":[{},{},{}]}""", "Avatar")
        assertEquals(VoiceArchetype.Neutral, g.archetype); assertEquals(0f, g.confidence, 0f)
        assertEquals(VoiceArchetype.Neutral, guess(null).archetype)
        assertEquals(VoiceArchetype.Neutral, guess("not json").archetype)
    }

    @Test fun confidenceGrowsWithEvidenceAndReasonsAreGiven() {
        val weak = guess(vroid("N00", "x", shoulder = 0.3f), "Fern"); val strong = guess(vroid("F00", "Haruna", listOf("J_Sec_L_Bust1", "J_Sec_L_SkirtSide0")), "Haruna")
        assertTrue(strong.confidence > weak.confidence); assertTrue(strong.reasons.isNotEmpty())
    }

    @Test fun traitsReadVrm1AndWorldPositions() {
        val j = """{"nodes":[{"name":"root","translation":[0,1,0],"children":[1,2,3]},{"name":"head","translation":[0,0.5,0]},{"name":"l","translation":[0.1,0,0]},{"name":"r","translation":[-0.1,0,0]}],
            "extensions":{"VRMC_vrm":{"meta":{"name":"One","authors":["A","B"]},"humanoid":{"humanBones":{"head":{"node":1},"leftUpperArm":{"node":2},"rightUpperArm":{"node":3}}},"expressions":{"preset":{"happy":{}},"custom":{"wink":{}}}}}}"""
        val t = AvatarTraitReader.read(j)
        assertEquals(listOf("One"), t.names); assertEquals("A, B", t.author); assertEquals(1.5f, t.headHeight!!, 1e-4f); assertEquals(0.2f, t.shoulderWidth!!, 1e-4f); assertEquals(listOf("happy", "wink"), t.expressions)
    }

    @Test fun glbJsonIsExtractedOnlyFromARealGlb() {
        val json = """{"a":1}""".toByteArray()
        fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        val glb = "glTF".toByteArray() + le(2) + le(20 + json.size) + le(json.size) + "JSON".toByteArray() + json
        assertEquals("""{"a":1}""", GlbJson.text(glb)); assertNull(GlbJson.text(byteArrayOf(1, 2, 3))); assertNull(GlbJson.text("glTF".toByteArray() + ByteArray(30)))
    }

    // ---- profiles ----

    @Test fun anAvatarAlwaysSoundsTheSame() = assertEquals(VoiceProfiles.of(VoiceArchetype.AnimeGirl, "id-1", "Kore"), VoiceProfiles.of(VoiceArchetype.AnimeGirl, "id-1", "Kore"))

    @Test fun differentAvatarsOfOneKindDoNotAllSoundAlike() {
        val ps = (1..12).map { VoiceProfiles.of(VoiceArchetype.AnimeGirl, "avatar-$it", "Kore") }
        assertTrue(ps.map { it.liveVoice }.toSet().size > 1); assertTrue(ps.map { it.livePitch }.toSet().size > 3)
    }

    @Test fun profilesStayInsideTheirRecipeAndUseListedVoices() {
        for (a in VoiceArchetype.entries) for (i in 1..40) {
            val p = VoiceProfiles.of(a, "seed-$i", "Kore")
            if (a == VoiceArchetype.Neutral) { assertEquals("Kore", p.liveVoice); assertEquals(1f, p.livePitch, 0f) }
            else { assertTrue("${a.name} ${p.liveVoice}", p.liveVoice in com.rishitgoklani.hermes_front_mobile.domain.live.LiveVoices.ALL); assertTrue(p.liveVoice in VoiceProfiles.voices(a)); assertTrue(p.style.isNotBlank()) }
            assertTrue(p.livePitch in LivePitchRange.MIN..LivePitchRange.MAX); assertTrue(p.ttsPitch in 0.5f..2f)
        }
    }

    @Test fun animeGirlsAreHighAndBigCharactersAreDeep() {
        for (i in 1..30) {
            assertTrue(VoiceProfiles.of(VoiceArchetype.AnimeGirl, "g$i", "Kore").livePitch in 1.08f..1.16f)
            val h = VoiceProfiles.of(VoiceArchetype.HeavyCharacter, "h$i", "Kore")
            assertTrue(h.livePitch in 0.8f..0.88f); assertTrue(h.liveVoice in setOf("Algenib", "Charon", "Orus", "Alnilam"))
        }
    }

    @Test fun aChosenPitchOverridesTheAutomaticOneAndIsClamped() {
        assertEquals(0.9f, VoiceProfiles.of(VoiceArchetype.AnimeGirl, "x", "Kore", pitch = 0.9f).livePitch, 0f)
        assertEquals(LivePitchRange.MAX, VoiceProfiles.of(VoiceArchetype.Man, "x", "Kore", pitch = 9f).livePitch, 0f)
        assertEquals(1f, VoiceProfiles.of(VoiceArchetype.Man, "x", "Kore", pitch = Float.NaN).livePitch, 0f)
    }

    @Test fun ttsMultipliesPersonaAndProfileWithinEngineLimits() {
        val p = VoiceProfiles.of(VoiceArchetype.HeavyCharacter, "x", "Kore")
        assertEquals(0.95f * p.ttsPitch, TtsVoice.pitch(0.95f, p), 1e-5f); assertEquals(1f, TtsVoice.pitch(1f, null), 0f); assertEquals(0.5f, TtsVoice.pitch(0.5f, p), 0f)
    }

    @Test fun archetypesParseLeniently() {
        assertEquals(VoiceArchetype.AnimeGirl, VoiceArchetype.parse("Anime girl")); assertEquals(VoiceArchetype.HeavyCharacter, VoiceArchetype.parse("monster"))
        assertEquals(VoiceArchetype.HeavyCharacter, VoiceArchetype.parse("big_character")); assertNull(VoiceArchetype.parse("auto")); assertNull(VoiceArchetype.parse("zzz")); assertNull(VoiceArchetype.parse(null))
        assertNotEquals(VoiceArchetype.parse("man"), VoiceArchetype.parse("woman"))
    }
}

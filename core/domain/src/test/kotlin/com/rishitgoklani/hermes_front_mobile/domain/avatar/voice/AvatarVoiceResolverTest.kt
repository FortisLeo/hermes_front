package com.rishitgoklani.hermes_front_mobile.domain.avatar.voice

import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot
import com.rishitgoklani.hermes_front_mobile.testing.FakeAvatarVoiceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarVoiceResolverTest {
    private val store = FakeAvatarVoiceStore()
    private var reads = 0
    private fun traits(n: String) = AvatarTraits(names = listOf(n), meshes = listOf("mesh_char_024"), materials = listOf("mat_24"), expressions = listOf("A", "E", "I", "O", "U", "Blink"))
    private val resolver = AvatarVoiceResolver(store, { id -> reads++; if (id == "missing") null else traits(if (id.startsWith("banana")) "Cool Banana" else id) }, { "Kore" })

    @Test fun eyesKeepTheSettingsVoice() = runBlocking { assertNull(resolver.profile(AvatarSlot.Eyes)) }

    @Test fun anAvatarIsClassifiedOnceAndRemembered() = runBlocking {
        val a = resolver.profile(AvatarSlot.Model("banana-1")); val b = resolver.profile(AvatarSlot.Model("banana-1"))
        assertEquals(VoiceArchetype.HeavyCharacter, a?.archetype); assertEquals(a, b); assertEquals(1, reads)
    }

    @Test fun theUsersChoiceBeatsTheGuess() = runBlocking {
        resolver.setOverride("banana-1", VoiceArchetype.AnimeGirl)
        assertEquals(VoiceArchetype.AnimeGirl, resolver.profile(AvatarSlot.Model("banana-1"))?.archetype)
        assertEquals(VoiceArchetype.AnimeGirl to true, resolver.describe("banana-1"))
        resolver.setOverride("banana-1", null)
        assertEquals(VoiceArchetype.HeavyCharacter to false, resolver.describe("banana-1"))
    }

    @Test fun anUnreadableModelKeepsTheSettingsVoice() = runBlocking {
        val p = resolver.profile(AvatarSlot.Model("missing"))
        assertEquals(VoiceArchetype.Neutral, p?.archetype); assertEquals("Kore", p?.liveVoice)
    }

    @Test fun anUnsureGuessFallsBackToTheSettingsVoice() = runBlocking {
        store.put("x", StoredVoice(detected = VoiceArchetype.Man, confidence = 0.1f))
        assertEquals(VoiceArchetype.Neutral, resolver.profile(AvatarSlot.Model("x"))?.archetype)
    }

    @Test fun userPitchReplacesTheAutomaticOneAndIsClamped() = runBlocking {
        resolver.setPitch("banana-1", 5f)
        assertEquals(LivePitchRange.MAX, resolver.profile(AvatarSlot.Model("banana-1"))?.livePitch)
    }

    @Test fun twoAvatarsOfOneKindSoundDifferentButEachIsStable() {
        val ps = (1..12).map { VoiceProfiles.of(VoiceArchetype.AnimeGirl, "avatar-$it", "Kore") }
        assertTrue(ps.map { it.liveVoice }.toSet().size > 1 || ps.map { it.livePitch }.toSet().size > 1)
        assertEquals(ps[3], VoiceProfiles.of(VoiceArchetype.AnimeGirl, "avatar-4", "Kore"))
        assertTrue(ps.all { it.livePitch in 1.08f..1.16f })
    }

    @Test fun forgettingClearsTheMemory() = runBlocking { resolver.profile(AvatarSlot.Model("banana-1")); resolver.forget("banana-1"); assertNull(store.get("banana-1")) }

    @Test fun styleSectionIsEmptyForTheSettingsVoiceAndNamedOtherwise() {
        assertEquals("", LiveVoiceStyle.section(null))
        val p = VoiceProfiles.of(VoiceArchetype.HeavyCharacter, "a", "Kore")
        assertTrue(LiveVoiceStyle.section(p).contains("YOUR VOICE")); assertNotEquals(LiveVoiceStyle.note(p), LiveVoiceStyle.note(null))
    }
}

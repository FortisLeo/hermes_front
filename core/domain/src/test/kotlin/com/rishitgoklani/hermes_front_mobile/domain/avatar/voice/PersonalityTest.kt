package com.rishitgoklani.hermes_front_mobile.domain.avatar.voice

import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot
import com.rishitgoklani.hermes_front_mobile.testing.FakeAvatarVoiceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalityTest {
    private val store = FakeAvatarVoiceStore().apply { map["a"] = StoredVoice(detected = VoiceArchetype.HeavyCharacter, confidence = 1f) }
    private val resolver = AvatarVoiceResolver(store, { null }, { "Kore" })
    private fun profile() = runBlocking { resolver.profile(AvatarSlot.Model("a"))!! }

    @Test fun eachAvatarKeepsItsOwnCharacter() {
        val first = Personalities.of(VoiceArchetype.HeavyCharacter, "a")
        assertEquals(first, Personalities.of(VoiceArchetype.HeavyCharacter, "a"))
        assertTrue((1..40).map { Personalities.of(VoiceArchetype.HeavyCharacter, "id$it") }.distinct().size > 1)
    }

    @Test fun theDefaultVoiceHasNoAutomaticCharacter() = assertEquals("", Personalities.of(VoiceArchetype.Neutral, "a"))

    @Test fun theProfileCarriesTheCharacterIntoThePrompt() {
        val section = LiveVoiceStyle.section(profile())
        assertTrue(section.contains("YOUR PERSONALITY"))
        assertTrue(section.contains("never changes what you may do"))
    }

    @Test fun theUsersTextWinsAndBlankGoesBackToAutomatic() = runBlocking {
        resolver.setPersonality("a", "  A pirate\n who loves maps. ")
        assertEquals("A pirate who loves maps.", profile().personality)
        assertTrue(resolver.personality("a").second)
        resolver.setPersonality("a", "   ")
        assertFalse(resolver.personality("a").second)
        assertEquals(Personalities.of(VoiceArchetype.HeavyCharacter, "a"), profile().personality)
    }

    @Test fun longTextIsCapped() = assertEquals(Personalities.MAX_CHARS, Personalities.clean("x".repeat(5000))!!.length)
}

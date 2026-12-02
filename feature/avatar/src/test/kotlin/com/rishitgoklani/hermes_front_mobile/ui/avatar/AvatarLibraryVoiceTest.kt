package com.rishitgoklani.hermes_front_mobile.ui.avatar

import com.rishitgoklani.hermes_front_mobile.domain.avatar.AvatarInstaller
import com.rishitgoklani.hermes_front_mobile.domain.avatar.CatalogAvatar
import com.rishitgoklani.hermes_front_mobile.domain.avatar.CatalogCollection
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarEntry
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSource
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarStatus
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.RemoveAvatar
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.SelectAvatar
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarTraits
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarVoiceResolver
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceArchetype
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile
import com.rishitgoklani.hermes_front_mobile.testing.FakeActiveSlotStore
import com.rishitgoklani.hermes_front_mobile.testing.FakeAvatarFiles
import com.rishitgoklani.hermes_front_mobile.testing.FakeAvatarLibrary
import com.rishitgoklani.hermes_front_mobile.testing.FakeAvatarVoiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AvatarLibraryVoiceTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private val source = object : com.rishitgoklani.hermes_front_mobile.domain.avatar.AvatarCatalogSource {
        override suspend fun collections() = emptyList<CatalogCollection>()
        override suspend fun avatars(collection: CatalogCollection) = emptyList<CatalogAvatar>()
        override suspend fun download(url: String) = ByteArray(0)
        override suspend fun thumbnail(url: String): ByteArray? = null
    }
    private val entry = AvatarEntry("b1", "Cool Banana", AvatarSource.UPLOAD, "CC0", "x", 1, 1, 1024, 1, null, null, 1, 1, AvatarStatus.OK)
    private val previews = mutableListOf<VoiceProfile>()

    private fun vm(): AvatarLibraryViewModel {
        val lib = FakeAvatarLibrary().also { kotlinx.coroutines.runBlocking { it.add(entry) } }; val act = FakeActiveSlotStore()
        val resolver = AvatarVoiceResolver(FakeAvatarVoiceStore(), { AvatarTraits(names = listOf("Cool Banana"), meshes = listOf("mesh_char_024"), materials = listOf("mat_24"), expressions = listOf("A", "E", "I", "O", "U", "Blink")) }, { "Kore" })
        return AvatarLibraryViewModel(source, AvatarInstaller { }, lib, act, SelectAvatar(lib, act) { 1L }, RemoveAvatar(lib, FakeAvatarFiles(), act), resolver, { p, _ -> previews += p })
    }

    @Test fun eachInstalledAvatarShowsItsDetectedVoice() = runTest {
        assertEquals(VoiceArchetype.HeavyCharacter to false, vm().state.value.voices["b1"]?.let { it.archetype to it.chosen })
    }

    @Test fun pickingAVoiceMarksItChosenAndAutoReturnsToDetected() = runTest {
        val v = vm()
        v.setVoice("b1", VoiceArchetype.AnimeGirl); assertEquals(VoiceArchetype.AnimeGirl to true, v.state.value.voices["b1"]?.let { it.archetype to it.chosen })
        v.setVoice("b1", null); assertEquals(VoiceArchetype.HeavyCharacter to false, v.state.value.voices["b1"]?.let { it.archetype to it.chosen })
    }

    @Test fun hearItPlaysTheAvatarsProfile() = runTest {
        val v = vm(); v.previewVoice("b1")
        assertEquals(listOf(VoiceArchetype.HeavyCharacter), previews.map { it.archetype })
    }

    @Test fun theUserCanRewriteAnAvatarsPersonality() {
        val v = vm()
        v.setPersonality("b1", "A pirate."); assertEquals("A pirate." to true, v.state.value.voices["b1"]?.let { it.personality to it.written })
        v.setPersonality("b1", null); assertEquals(false, v.state.value.voices["b1"]?.written)
    }
}

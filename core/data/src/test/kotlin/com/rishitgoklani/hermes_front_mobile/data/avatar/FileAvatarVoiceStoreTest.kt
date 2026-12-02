package com.rishitgoklani.hermes_front_mobile.data.avatar

import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.StoredVoice
import com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceArchetype
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileAvatarVoiceStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun roundTripsAndSurvivesANewInstance() = runBlocking {
        val f = tmp.newFolder().resolve("voices.json")
        FileAvatarVoiceStore(f).put("a", StoredVoice(VoiceArchetype.AnimeGirl, 0.9f, VoiceArchetype.Man, 1.1f))
        assertEquals(StoredVoice(VoiceArchetype.AnimeGirl, 0.9f, VoiceArchetype.Man, 1.1f), FileAvatarVoiceStore(f).get("a"))
    }

    @Test fun removeDropsOnlyThatAvatar() = runBlocking {
        val s = FileAvatarVoiceStore(tmp.newFolder().resolve("v.json"))
        s.put("a", StoredVoice(override = VoiceArchetype.Kid)); s.put("b", StoredVoice(override = VoiceArchetype.Robot)); s.remove("a")
        assertNull(s.get("a")); assertEquals(VoiceArchetype.Robot, s.get("b")?.override)
    }

    @Test fun aCorruptFileReadsAsEmptyAndIsRepaired() = runBlocking {
        val f = tmp.newFolder().resolve("v.json").also { it.writeText("{not json") }
        val s = FileAvatarVoiceStore(f)
        assertNull(s.get("a")); s.put("a", StoredVoice(detected = VoiceArchetype.Lady)); assertEquals(VoiceArchetype.Lady, s.get("a")?.detected)
    }
}

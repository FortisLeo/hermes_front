package com.rishitgoklani.hermes_front_mobile.domain.live

import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarEntry
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSource
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarStatus
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAppStateTest {
    private val luna = AvatarEntry("a", "Luna", AvatarSource.UPLOAD, "CC0", "x", 1, 1, 1024, 1, null, null, 1, 1, AvatarStatus.OK)

    @Test fun eyesSlotSaysTheFaceIsTheEyes() = assertTrue(LiveAppState.face(AvatarSlot.Eyes, emptyList()).contains("eyes"))

    @Test fun avatarSlotNamesTheAvatarAndDeniesTheEyes() {
        val s = LiveAppState.face(AvatarSlot.Model("a"), listOf(luna))
        assertTrue(s.contains("3D avatar called Luna")); assertTrue(s.contains("not the eyes"))
    }

    @Test fun unknownAvatarStillSaysAvatar() = assertTrue(LiveAppState.face(AvatarSlot.Model("zz"), listOf(luna)).startsWith("Your face is now a 3D avatar,"))
}

package com.rishitgoklani.hermes_front_mobile.domain.avatar.library

import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot.Eyes
import com.rishitgoklani.hermes_front_mobile.testing.FakeActiveSlotStore
import com.rishitgoklani.hermes_front_mobile.testing.FakeAvatarFiles
import com.rishitgoklani.hermes_front_mobile.testing.FakeAvatarLibrary
import com.rishitgoklani.hermes_front_mobile.testing.FakeNativeGlSwitch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PrepareAvatarStartupTest {
    private fun entry(id: String, status: AvatarStatus) = AvatarEntry(id, id, AvatarSource.UPLOAD, "CC0", "", 1, 1, 1024, 1, null, null, 0, 0, status)

    @Test fun aModelThatCrashedTheAppIsMarkedBrokenAndTheFaceFallsBackBeforeTheGateOpens() = runTest {
        val lib = FakeAvatarLibrary(listOf(entry("a", AvatarStatus.PENDING))); val slot = FakeActiveSlotStore(AvatarSlot.Model("a"))
        val prep = PrepareAvatarStartup(ReconcilePending(lib, slot), slot)
        assertFalse(prep.gate.isOpen)
        val broken = prep(avatarOn = true)
        assertEquals(listOf("a"), broken.map { it.id }); assertEquals(AvatarStatus.BROKEN, lib.get("a")!!.status); assertEquals(Eyes, slot.current())
        assertTrue(prep.gate.isOpen)
    }

    @Test fun theSafetyFallbackShowsTheEyes() = runTest {
        val lib = FakeAvatarLibrary(listOf(entry("a", AvatarStatus.OK))); val slot = FakeActiveSlotStore(AvatarSlot.Model("a"))
        PrepareAvatarStartup(ReconcilePending(lib, slot), slot)(avatarOn = false)
        assertEquals(Eyes, slot.current()); assertEquals(AvatarStatus.OK, lib.get("a")!!.status)
    }

    @Test fun aHealthyAvatarIsLeftAlone() = runTest {
        val lib = FakeAvatarLibrary(listOf(entry("a", AvatarStatus.OK))); val slot = FakeActiveSlotStore(AvatarSlot.Model("a"))
        assertTrue(PrepareAvatarStartup(ReconcilePending(lib, slot), slot)(avatarOn = true).isEmpty())
        assertEquals(AvatarSlot.Model("a"), slot.current())
    }

    @Test fun theGateOpensAndTheFallbackStillAppliesWhenReconcilingFails() = runTest {
        val errors = mutableListOf<Exception>()
        val failing = object : AvatarLibrary by FakeAvatarLibrary() {
            override suspend fun get(id: String): AvatarEntry? = throw IllegalStateException("db locked")
        }
        val slot = FakeActiveSlotStore(AvatarSlot.Model("a"))
        val prep = PrepareAvatarStartup(ReconcilePending(failing, slot), slot, onError = { errors += it })
        assertTrue(prep(avatarOn = false).isEmpty())
        assertTrue(prep.gate.isOpen); assertEquals(1, errors.size); assertEquals(Eyes, slot.current())
    }

    @Test fun theCarouselSwitchAnswersOnlyAfterTheGateOpens() = runTest {
        val gate = StartupGate(); val sw = GatedNativeGlSwitch(FakeNativeGlSwitch(true), gate)
        val answer = async { sw.disabled() }
        runCurrent(); assertFalse(answer.isCompleted)
        gate.open(); assertTrue(answer.await())
        sw.setDisabled(false); assertFalse(sw.disabled())
    }

    @Test fun theStartupAvatarWaitsForTheGateSoACrashedModelIsNeverPreloaded() = runTest {
        val lib = FakeAvatarLibrary(listOf(entry("a", AvatarStatus.PENDING))); val slot = FakeActiveSlotStore(AvatarSlot.Model("a"))
        val files = FakeAvatarFiles().also { it.models["a"] = ByteArray(1) }
        val prep = PrepareAvatarStartup(ReconcilePending(lib, slot), slot)
        val pick = async { StartupAvatar(lib, slot, files, FakeNativeGlSwitch(), ready = prep.gate::await)() }
        runCurrent(); assertFalse(pick.isCompleted)
        prep(avatarOn = true)
        assertNull(pick.await())
    }
}

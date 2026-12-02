package com.rishitgoklani.hermes_front_mobile.domain.appstate

import app.cash.turbine.test
import com.rishitgoklani.hermes_front_mobile.domain.a2ui.A2uiStore
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarEntry
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSource
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarStatus
import com.rishitgoklani.hermes_front_mobile.domain.face.FaceController
import com.rishitgoklani.hermes_front_mobile.domain.face.Mood
import com.rishitgoklani.hermes_front_mobile.domain.safety.KillSwitch
import com.rishitgoklani.hermes_front_mobile.testing.FakeActiveSlotStore
import com.rishitgoklani.hermes_front_mobile.testing.FakeAvatarLibrary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStateTest {
    private val luna = AvatarEntry("a", "Luna", AvatarSource.UPLOAD, "CC0", "x", 1, 1, 1024, 1, null, null, 1, 1, AvatarStatus.OK)

    private class Fixed(override val section: String, val data: JsonObject) : AppStateProvider { override suspend fun snapshot() = data }

    @Test fun snapshotHoldsEverySectionOrJustTheAskedOne() = runTest {
        val r = AppStateRegistry(listOf(Fixed("a", buildJsonObject { put("x", 1) }), Fixed("b", buildJsonObject { put("y", 2) })))
        assertEquals(setOf("a", "b"), r.snapshot()!!.keys)
        assertEquals(setOf("b"), r.snapshot("B")!!.keys)
        assertNull(r.snapshot("nope"))
    }

    @Test fun theToolReturnsTheSnapshotAndNamesSectionsOnAMiss() = runTest {
        val tool = appStateCapability(AppStateRegistry(listOf(Fixed("a", buildJsonObject { put("x", 1) }))))
        assertEquals("completed", tool.executor.execute(buildJsonObject {}).status)
        val bad = tool.executor.execute(buildJsonObject { put("section", "zz") })
        assertEquals("failed", bad.status); assertTrue(bad.message.contains("a"))
    }

    @Test fun faceSnapshotSaysEyesThenAvatarWithTheInstalledList() = runTest {
        val slots = FakeActiveSlotStore(); val face = FaceController(backgroundScope); face.setMood(Mood.Happy)
        val p = FaceStateProvider(slots, FakeAvatarLibrary(listOf(luna)), face)
        assertEquals("eyes", p.snapshot()["mode"]!!.jsonPrimitive.content)
        slots.set(AvatarSlot.Model("a"))
        val s = p.snapshot()
        assertEquals("avatar_3d", s["mode"]!!.jsonPrimitive.content); assertEquals("Luna", s["active_avatar"]!!.jsonPrimitive.content)
        assertEquals("Happy", s["mood"]!!.jsonPrimitive.content)
    }

    @Test fun swipingEmitsTheCurrentFaceThenEachChange() = runTest {
        val slots = FakeActiveSlotStore()
        FaceStateProvider(slots, FakeAvatarLibrary(listOf(luna)), FaceController(backgroundScope)).changes.test {
            assertTrue(awaitItem().contains("eyes"))
            slots.set(AvatarSlot.Model("a")); assertTrue(awaitItem().contains("Luna"))
            slots.set(AvatarSlot.Eyes); assertTrue(awaitItem().contains("eyes"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun updatesMergeEveryProvidersChangesTaggedWithTheirSection() = runTest {
        val kill = KillSwitch(); val ui = UiContext()
        val r = AppStateRegistry(listOf(SafetyStateProvider(kill, MutableStateFlow(false)), ScreenStateProvider(ui, A2uiStore())))
        r.updates().test {
            val first = listOf(awaitItem(), awaitItem()).associate { it.section to it.text }
            assertTrue(first.getValue("screen").contains("face")); assertTrue(first.getValue("safety").contains("normally"))
            kill.trigger("test"); val k = awaitItem(); assertEquals("safety", k.section); assertTrue(k.text.contains("kill switch is ON"))
            ui.setScreen("settings"); val s = awaitItem(); assertEquals("screen", s.section); assertTrue(s.text.contains("settings"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun safetySnapshotReportsKillSwitchAndSafeMode() = runTest {
        val kill = KillSwitch().also { it.trigger("why") }
        val s = SafetyStateProvider(kill, MutableStateFlow(true)).snapshot()
        assertTrue(s["kill_switch_active"]!!.jsonPrimitive.boolean); assertTrue(s["safe_mode"]!!.jsonPrimitive.boolean); assertEquals("why", s["kill_reason"]!!.jsonPrimitive.content)
    }

    @Test fun screenSnapshotAndPipAreReported() = runTest {
        val ui = UiContext().also { it.setScreen("chat"); it.setPip(true) }
        val s = ScreenStateProvider(ui, A2uiStore()).snapshot()
        assertEquals("chat", s["screen"]!!.jsonPrimitive.content); assertTrue(s["picture_in_picture"]!!.jsonPrimitive.boolean)
        assertNotNull(s["a2ui_surfaces"])
    }

    @Test fun minimisedAndFloatingAreReportedAndPushed() = runTest {
        val ui = UiContext(); val p = ScreenStateProvider(ui, A2uiStore())
        assertEquals(false, p.snapshot()["app_minimised"]!!.jsonPrimitive.boolean)
        ui.setVisible(false); ui.setFloating(true)
        val s = p.snapshot(); assertTrue(s["app_minimised"]!!.jsonPrimitive.boolean); assertTrue(s["avatar_floating_bottom_right"]!!.jsonPrimitive.boolean)
        p.changes.test { assertTrue(awaitItem().contains("bottom right")); ui.setFloating(false); assertEquals("The app is minimised.", awaitItem()); cancelAndIgnoreRemainingEvents() }
    }
}

class VoiceStyleStateTest {
    @Test fun reportsTheFacesVoiceOrTheSettingsVoice() = runTest {
        val heavy = com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfiles.of(com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceArchetype.HeavyCharacter, "a", "Kore")
        val on = VoiceStyleStateProvider { heavy }.snapshot()
        assertEquals("big_character", on["archetype"]?.jsonPrimitive?.content); assertTrue(on["voice_matches_avatar"]!!.jsonPrimitive.boolean)
        val off = VoiceStyleStateProvider { null }.snapshot()
        assertEquals("settings_voice", off["archetype"]?.jsonPrimitive?.content)
    }
}

package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.behavior.RunCapability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry
import com.rishitgoklani.hermes_front_mobile.domain.eval.EvalProfile
import com.rishitgoklani.hermes_front_mobile.domain.eval.ToolEffects
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveCall
import com.rishitgoklani.hermes_front_mobile.domain.live.LivePrompt
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveToolBridge
import com.rishitgoklani.hermes_front_mobile.domain.root.AdvertisedTools
import com.rishitgoklani.hermes_front_mobile.domain.root.RootMessages
import com.rishitgoklani.hermes_front_mobile.domain.root.RootRules
import com.rishitgoklani.hermes_front_mobile.testing.FakeRootAccess
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the virtual screen tools reach a model: root, eval mode, the Live bridge and the prompt. */
class VirtualScreenModelAccessTest {
    private val f = VScreenFixture()
    private val names = listOf("vscreen_open", "vscreen_observe", "vscreen_act", "vscreen_close", "vscreen_status")

    @Test fun withoutRootTheyAreNotOfferedAndSayWhy() = runTest {
        val root = FakeRootAccess(rooted = false)
        val registry = CapabilityRegistry(f.tools.values.map { RootRules(root).apply(it) })
        assertTrue(AdvertisedTools(registry, root).list().isEmpty())
        val r = registry.get("vscreen_open")!!.executor.execute(args("app" to "Settings"))
        assertEquals(RootMessages.NEEDS_ROOT, r.message); assertEquals(0, f.phone.created)
    }

    @Test fun thePromptNamesThemOnlyOnARootedPhone() {
        names.forEach { assertTrue(it, it in LivePrompt.build()) }
        names.forEach { assertFalse(it, it in LivePrompt.build(rooted = false)) }
    }

    @Test fun evalModeKnowsWhatEachDoes() {
        assertTrue(ToolEffects.readsOnly("vscreen_observe", JsonObject(emptyMap())) && ToolEffects.readsOnly("vscreen_status", JsonObject(emptyMap())))
        listOf("vscreen_open", "vscreen_act", "vscreen_close").forEach {
            assertFalse(it, ToolEffects.runsReal(it, JsonObject(emptyMap()), EvalProfile.Dry))
            assertTrue(it, ToolEffects.runsReal(it, JsonObject(emptyMap()), EvalProfile.Ui))
        }
    }

    @Test fun aPictureReachesTheLiveModelAsAFrameAndTheScreenTextStays() = runTest {
        f.opened()
        val registry = CapabilityRegistry(f.tools.values.toList())
        val bridge = LiveToolBridge(registry, RunCapability(registry), emptySet()).also { it.declarations() }
        val r = bridge.execute(LiveCall("1", "vscreen_observe", args("screenshot" to true)))
        assertArrayEquals(byteArrayOf(1, 2, 3), r.frame)
        assertTrue("observation_id" in r.response.toString()); assertFalse("AQID" in r.response.toString())
        val plain = bridge.execute(LiveCall("2", "vscreen_observe", args()))
        assertEquals(null, plain.frame); assertTrue(ActionResult.COMPLETED in plain.response.toString())
    }
}

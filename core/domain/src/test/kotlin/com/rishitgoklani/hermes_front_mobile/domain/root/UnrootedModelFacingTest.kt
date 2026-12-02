package com.rishitgoklani.hermes_front_mobile.domain.root

import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.appstate.PhoneStateProvider
import com.rishitgoklani.hermes_front_mobile.domain.behavior.RunCapability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry
import com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesPlace
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveCall
import com.rishitgoklani.hermes_front_mobile.domain.live.LivePrompt
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveToolBridge
import com.rishitgoklani.hermes_front_mobile.testing.FakeRootAccess
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the models are told and offered on a phone without root. */
class UnrootedModelFacingTest {
    private val registry = CapabilityRegistry(listOf(Capability("shell", "Run.") { ActionResult.completed("ran") }, Capability("battery", "Battery.") { ActionResult.completed("50") }))

    @Test fun geminiIsNotOfferedRootOnlyToolsAndACallSaysWhy() = runTest {
        val tools = AdvertisedTools(registry, FakeRootAccess(rooted = false))
        val bridge = LiveToolBridge(registry, RunCapability(registry), setOf("shell", "battery"), unavailable = tools::unavailable)
        assertEquals(listOf("battery"), bridge.declarations(all = true).map { it.name })
        val r = bridge.execute(LiveCall("1", "shell", JsonObject(emptyMap())))
        assertEquals(RootMessages.NEEDS_ROOT, r.response["message"]!!.jsonPrimitive.content)
    }

    @Test fun theBriefingOnAnUnrootedPhoneNeverPromisesAShell() {
        val p = LivePrompt.build(rooted = false)
        assertTrue("THIS PHONE IS NOT ROOTED" in p)
        assertFalse("root shell" in p); assertFalse("shell only when" in p)
        ToolRootNeeds.FALLBACK.keys.forEach { assertTrue(it, it in p) }
    }

    @Test fun theDefaultBriefingIsTheRootedTermuxPhone() {
        val p = LivePrompt.build()
        assertTrue("root shell" in p); assertTrue("Termux on the same phone" in p); assertFalse("NOT ROOTED" in p)
    }

    @Test fun theBriefingSaysWhereHermesIs() {
        val remote = LivePrompt.build(hermes = HermesPlace.Remote)
        assertFalse("Termux" in remote); assertTrue("computer or server" in remote); assertTrue("hermes_task" in remote)
        val none = LivePrompt.build(hermes = HermesPlace.NotSetUp)
        assertFalse("Termux" in none); assertTrue("HERMES IS NOT CONNECTED" in none); assertTrue("do not call hermes_task" in none)
        assertTrue("payment stop survives without Hermes", "UPI PIN" in none && "otp_latest" in none)
    }

    @Test fun hermesPlaceComesFromTheConfiguredAddressAndKey() {
        assertEquals(HermesPlace.NotSetUp, HermesPlace.of(HermesConfig()))
        assertEquals(HermesPlace.SamePhone, HermesPlace.of(HermesConfig(apiKey = "k")))
        assertEquals(HermesPlace.Remote, HermesPlace.of(HermesConfig(baseUrl = "https://hermes.example.com", apiKey = "k")))
    }

    @Test fun appStateTellsTheTruthAboutThePhone() = runTest {
        val p = PhoneStateProvider(FakeRootAccess(rooted = false), { HermesConfig() })
        val s = p.snapshot()
        assertEquals("false", s["rooted"]!!.jsonPrimitive.content); assertTrue("shell" in s["unavailable_tools"].toString())
        assertEquals("not set up", s["hermes"]!!.jsonPrimitive.content)
        assertTrue("not rooted" in p.changes.first())
        assertFalse("unavailable_tools" in PhoneStateProvider(FakeRootAccess(rooted = true), { HermesConfig() }).snapshot())
    }
}

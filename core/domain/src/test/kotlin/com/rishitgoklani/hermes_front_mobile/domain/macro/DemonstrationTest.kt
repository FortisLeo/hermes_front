package com.rishitgoklani.hermes_front_mobile.domain.macro

import com.rishitgoklani.hermes_front_mobile.domain.behavior.RunCapability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DemonstrationTest {
    private val macros = MacroRecorder()
    private val demo = Demonstration(macros) { DemoSurroundings("me", setOf("home"), setOf("keyboard")) }
    private fun tools() = demo.lesson.value!!.steps.map { it.tool }

    @Test fun openingAnAppFromHomeThenTappingBecomesSteps() {
        demo.start("train")
        demo.on(UserAction.Screen("home")); demo.on(UserAction.Click("home", text = "Trains"))
        demo.on(UserAction.Screen("rail")); demo.on(UserAction.Click("rail", text = "Live status"))
        assertEquals(listOf("app_open", "ui_wait_for", "ui_click"), tools())
        assertEquals("rail", demo.lesson.value!!.steps[0].args["name"]!!.jsonPrimitive.content)
    }

    @Test fun screensInsideAnAppAreNotReopened() {
        demo.start("a"); demo.on(UserAction.Screen("rail")); demo.on(UserAction.Click("rail", text = "Next")); demo.on(UserAction.Screen("rail"))
        assertEquals(1, tools().count { it == "app_open" })
    }

    @Test fun typingKeepsOnlyTheFinalText() {
        demo.start("a"); listOf("1", "12", "123").forEach { demo.on(UserAction.Typed("rail", it, "rail:id/number")) }
        assertEquals(listOf("ui_type"), tools())
        assertEquals("123", demo.lesson.value!!.steps[0].args["text"]!!.jsonPrimitive.content)
    }

    @Test fun passwordsAndCodesAreNeverRecorded() {
        demo.start("a"); demo.on(UserAction.Typed("bank", "", "bank:id/field", secret = true)); demo.on(UserAction.Typed("bank", "4321", "bank:id/otp_input"))
        assertTrue(tools().isEmpty()); assertEquals(1, demo.lesson.value!!.notes.size)
    }

    @Test fun learningStopsBeforeAPayment() {
        demo.start("a"); demo.on(UserAction.Click("shop", text = "Checkout")); demo.on(UserAction.Click("shop", text = "Place order")); demo.on(UserAction.Click("shop", text = "Done"))
        assertEquals(listOf("ui_wait_for", "ui_click"), tools()); assertTrue(demo.lesson.value!!.stoppedAtPayment)
    }

    @Test fun thisAppAndTheKeyboardAreIgnored() {
        demo.start("a"); demo.on(UserAction.Click("me", text = "Save")); demo.on(UserAction.Click("keyboard", text = "q"))
        assertTrue(tools().isEmpty()); assertNull(demo.finish()); assertNull(macros.get("a"))
    }

    @Test fun finishingSavesAMacro() {
        demo.start("a"); demo.on(UserAction.Click("rail", text = "Go")); demo.finish()
        assertEquals(2, macros.get("a")!!.size)
    }

    @Test fun theMacroToolTeachesAndSaves() = runBlocking {
        var left = false
        val record = macroCapabilities(macros, { RunCapability(CapabilityRegistry(emptyList())) }, demo, { left = true }).first { it.name == "macro_record" }
        assertEquals(ActionResult.COMPLETED, record.executor.execute(buildJsonObject { put("action", "teach"); put("name", "x") }).status)
        assertTrue(left); demo.on(UserAction.Click("rail", text = "Go"))
        assertEquals(ActionResult.COMPLETED, record.executor.execute(buildJsonObject { put("action", "stop") }).status)
        assertEquals(2, macros.get("x")!!.size)
    }
}

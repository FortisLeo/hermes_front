package com.rishitgoklani.hermes_front_mobile.domain.eval

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvalModeTest {
    private var real = 0
    private fun cap(name: String) = Capability(name, "d") { real++; ActionResult.completed("real") }
    private fun args(vararg p: Pair<String, String>) = buildJsonObject { p.forEach { (k, v) -> put(k, v) } }
    private val mode = EvalMode(clock = { 1000L })
    private suspend fun call(tool: String, a: JsonObject = JsonObject(emptyMap()), source: String = CallSource.BRIDGE) =
        withContext(CallSource(source)) { mode.wrap(cap(tool)).executor.execute(a) }

    @Test fun everyToolInThePhoneSnapshotIsClassified() {
        val text = javaClass.classLoader.getResourceAsStream("bridge-tools.json")!!.bufferedReader().readText()
        val root = Json.parseToJsonElement(text)
        val tools = (if (root is JsonObject) root["tools"]!!.jsonArray else root.jsonArray).map { it.jsonObject["name"]!!.jsonPrimitive.content }
        val missing = tools.filter { it !in ToolEffects.known && it !in ToolEffects.EVAL_DENIED && it !in ToolEffects.MULTI_TOUCH }
        assertTrue("unclassified tools: $missing", missing.isEmpty())
    }

    @Test fun forwardsWhenEvalModeIsOff() = runTest { call("sms_send"); assertEquals(1, real); assertTrue(mode.calls().isEmpty()) }

    @Test fun readOnlyToolsRunAndAreRecorded() = runTest {
        mode.start(EvalProfile.Dry); call("battery")
        assertEquals(1, real); assertEquals("real", mode.calls().single().mode); assertEquals("bridge", mode.calls().single().source)
    }

    @Test fun sideEffectsAreFakedWithADryRunMarker() = runTest {
        mode.start(EvalProfile.Dry)
        val r = call("timer_start", args("name" to "pasta", "duration" to "5 min"))
        assertEquals(0, real); assertEquals("completed", r.status); assertEquals("dry_run", r.data!!["eval"]!!.jsonPrimitive.content)
        assertTrue(r.message.contains("pasta"))
    }

    @Test fun smsStillNeedsConfirmInDryRun() = runTest {
        mode.start(EvalProfile.Dry)
        assertEquals("failed", call("sms_send", args("to" to "+911234567890", "text" to "hi")).status)
        assertEquals("completed", call("sms_send", buildJsonObject { put("to", "+911234567890"); put("text", "hi"); put("confirm", true) }).status)
    }

    @Test fun mixedToolsReadWithoutALevelAndFakeWithOne() = runTest {
        mode.start(EvalProfile.Dry); call("volume"); assertEquals(1, real)
        call("volume", args("level" to "30")); assertEquals(1, real)
    }

    @Test fun uiProfileRunsTapsForRealButNotPayments() = runTest {
        mode.start(EvalProfile.Ui)
        call("ui_click", args("text" to "Add to cart")); assertEquals(1, real)
        val denied = withContext(CallSource(CallSource.BRIDGE)) { mode.wrap(cap("ui_click"), { _, a -> PaymentGuard.match(a["text"]?.jsonPrimitive?.content) }).executor.execute(args("text" to "Place order")) }
        assertEquals(ActionResult.DENIED, denied.status); assertEquals(1, real)
    }

    @Test fun dryProfileFakesTapsAndShellInputButRunsReadOnlyShell() = runTest {
        mode.start(EvalProfile.Dry)
        call("ui_click", args("text" to "x")); call("shell", args("cmd" to "input tap 1 2")); assertEquals(0, real)
        call("shell", args("cmd" to "dumpsys battery | head -3")); assertEquals(1, real)
    }

    @Test fun pinchAndOtpAreRefusedInEveryProfile() = runTest {
        for (p in EvalProfile.entries) { mode.start(p); assertEquals(ActionResult.DENIED, call("ui_pinch").status); assertEquals(ActionResult.DENIED, call("otp_latest").status) }
        assertEquals(0, real)
    }

    @Test fun injectedFailureReplacesTheNthCallOnly() = runTest {
        mode.start(EvalProfile.Dry, listOf(Injection("battery", 2, ActionResult.failed("boom"))))
        assertEquals("completed", call("battery").status); assertEquals("failed", call("battery").status); assertEquals("completed", call("battery").status)
        assertEquals(listOf("real", "injected", "real"), mode.calls().map { it.mode })
    }

    @Test fun recordIsBoundedAndStartClearsIt() = runTest {
        val small = EvalMode(capacity = 3); small.start(EvalProfile.Dry)
        repeat(5) { withContext(CallSource(CallSource.LIVE)) { small.wrap(cap("battery")).executor.execute(JsonObject(emptyMap())) } }
        assertEquals(listOf(3, 4, 5), small.calls().map { it.seq }); assertEquals(3, small.jsonl().lines().count { it.isNotBlank() })
        small.start(EvalProfile.Dry); assertTrue(small.calls().isEmpty())
    }

    private class MemoryStore(var saved: Pair<EvalProfile, Long>? = null) : EvalStore {
        override fun save(profile: EvalProfile, atMs: Long) { saved = profile to atMs }
        override fun clear() { saved = null }
        override fun load() = saved
    }

    @Test fun aRestartedAppStaysInEvalModeAndSaysItRestarted() {
        val store = MemoryStore(); var now = 1_000L
        EvalMode({ now }, store = store).start(EvalProfile.Ui)
        val reborn = EvalMode({ now + 5_000 }, store = store).apply { restore() }
        assertTrue(reborn.active); assertEquals(EvalProfile.Ui, reborn.profile); assertEquals(listOf(EvalMode.RESTART_MARK), reborn.calls().map { it.tool })
        reborn.stop(); assertEquals(null, store.saved)
        assertFalse(EvalMode({ now }, store = store).apply { restore() }.active)
    }

    @Test fun aRunLeftOpenLongAgoIsNotRestored() {
        val store = MemoryStore(EvalProfile.Dry to 0L)
        assertFalse(EvalMode({ 2 * 60 * 60_000L }, store = store).apply { restore() }.active); assertEquals(null, store.saved)
    }

    @Test fun readOnlyShellRejectsChainingAndWrites() {
        assertTrue(ReadOnlyShell.allowed("dumpsys battery | grep level")); assertTrue(ReadOnlyShell.allowed("settings get global x"))
        listOf("rm -rf /sdcard/x", "cat a > b", "ls; reboot", "echo $(id)", "settings put global x 1", "input tap 1 2").forEach { assertFalse(it, ReadOnlyShell.allowed(it)) }
    }

    @Test fun uiShellAllowsTapsButNotPowerKeysOrChains() {
        assertTrue(UiShell.allowed("input tap 10 20")); assertTrue(UiShell.allowed("input keyevent KEYCODE_BACK"))
        assertFalse(UiShell.allowed("input keyevent KEYCODE_POWER")); assertFalse(UiShell.allowed("input tap 1 2; reboot"))
    }
}

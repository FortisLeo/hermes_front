package com.rishitgoklani.hermes_front_mobile.domain.root

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry
import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.CommandResult
import com.rishitgoklani.hermes_front_mobile.testing.FakeCommandRunner
import com.rishitgoklani.hermes_front_mobile.testing.FakePublicRadios
import com.rishitgoklani.hermes_front_mobile.testing.FakeRootAccess
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootRulesTest {
    private fun args(vararg p: Pair<String, String>) = JsonObject(p.associate { it.first to JsonPrimitive(it.second) })
    private fun cap(name: String, says: String = "root way") = Capability(name, "Does $name.") { ActionResult.completed(says) }
    private val snapshot = Json.parseToJsonElement(javaClass.getResource("/bridge-tools.json")!!.readText()).jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    @Test fun everyToolInThePhoneSnapshotSaysWhatItNeedsFromRoot() {
        val missing = snapshot.filter { ToolRootNeeds.of(it) == null }
        assertTrue("tools with no root classification (add them to ToolRootNeeds): $missing", missing.isEmpty())
    }

    @Test fun theClassificationNamesOnlyRealToolsAndEachOnce() {
        val all = ToolRootNeeds.REQUIRED.toList() + ToolRootNeeds.FALLBACK.keys + ToolRootNeeds.NONE
        assertEquals("a tool is in two classes", all.size, all.toSet().size)
        assertEquals(emptyList<String>(), all.filter { it !in snapshot })
    }

    @Test fun aRootOnlyToolIsRefusedWithASpeakableReasonAndNeverRuns() = runTest {
        var ran = false
        val shell = Capability("shell", "d") { ran = true; ActionResult.completed() }
        val r = RootRules(FakeRootAccess(rooted = false)).apply(shell).executor.execute(args("cmd" to "ls"))
        assertEquals(ActionResult.FAILED, r.status); assertEquals(RootMessages.NEEDS_ROOT, r.message); assertFalse(ran)
        assertTrue(RootRules(FakeRootAccess(rooted = true)).apply(shell).executor.execute(args()).status == ActionResult.COMPLETED && ran)
    }

    @Test fun aFallbackToolTakesTheRootWayOnlyWithRoot() = runTest {
        val root = FakeRootAccess(rooted = false)
        val c = RootRules(root, mapOf("radio" to ActionExecutor { ActionResult.completed("plain way") })).apply(cap("radio"))
        assertEquals("plain way", c.executor.execute(args()).message)
        root.rooted = true; root.recheck()
        assertEquals("root way", c.executor.execute(args()).message)
    }

    @Test fun aMissingPlatformApiFailsInsteadOfCrashing() = runTest {
        val c = RootRules(FakeRootAccess()).apply(Capability("vibrate", "d") { throw NoSuchMethodError("VibratorManager") })
        assertEquals(ActionResult.FAILED, c.executor.execute(args()).status)
    }

    @Test fun withoutRootTheOfferedListDropsRootOnlyToolsAndSaysWhatIsReduced() = runTest {
        val tools = AdvertisedTools(CapabilityRegistry(listOf(cap("shell"), cap("radio"), cap("battery"))), FakeRootAccess(rooted = false, known = false))
        val listed = tools.list()
        assertEquals(listOf("radio", "battery"), listed.map { it.name })
        assertTrue("not rooted" in listed[0].description); assertEquals("Does battery.", listed[1].description)
        assertEquals(RootMessages.NEEDS_ROOT, tools.unavailable("shell")); assertNull(tools.unavailable("battery"))
    }

    @Test fun withRootEverythingIsOfferedUnchanged() = runTest {
        val tools = AdvertisedTools(CapabilityRegistry(listOf(cap("shell"), cap("radio"))), FakeRootAccess(rooted = true))
        assertEquals(listOf("Does shell.", "Does radio."), tools.list().map { it.description })
    }

    @Test fun rootOnlyToolsStayHiddenUntilTheProbeSaysYes() {
        val tools = AdvertisedTools(CapabilityRegistry(listOf(cap("shell"))), FakeRootAccess(rooted = true, known = false))
        assertTrue(tools.listNow().isEmpty())
    }

    @Test fun unrootedSystemReportUsesPublicReadingsAndSaysWhatIsMissing() = runTest {
        val r = UnrootedSystemReport { s -> if (s == "cpu") null else "$s: fine" }.execute(JsonObject(mapOf("sections" to Json.parseToJsonElement("""["memory","cpu"]"""))))
        assertEquals("memory: fine\ncpu: not available without root", r.message)
        assertTrue(UnrootedSystemReport { it }.execute(args()).message.startsWith("memory"))
    }

    @Test fun unrootedPackageInfoValidatesTheNameAndReportsMissingApps() = runTest {
        val tool = UnrootedPackageInfo { p -> if (p == "com.example.app") "com.example.app 1.0" else null }
        assertEquals("com.example.app 1.0", tool.execute(args("package" to "com.example.app")).message)
        assertTrue("not installed" in tool.execute(args("package" to "com.other.app")).message)
        assertEquals(ActionResult.FAILED, tool.execute(args("package" to "x; rm")).status)
    }

    @Test fun unrootedLogsRunUnprivilegedAndRefuseKernelLogs() = runTest {
        val shell = FakeCommandRunner(CommandResult(0, "line"))
        val tool = UnrootedDeviceLogs(shell)
        val r = tool.execute(args("kind" to "recent"))
        assertTrue("only Deskbot's own" in r.message && "line" in r.message); assertTrue(shell.calls.single().second == false)
        assertTrue(tool.execute(args("kind" to "kernel")).message.startsWith(RootMessages.NEEDS_ROOT))
        assertEquals(1, shell.calls.size)
        assertEquals(ActionResult.FAILED, tool.execute(args("kind" to "nope")).status)
    }

    @Test fun unrootedRadioReadsAndHandsSwitchingToTheUser() = runTest {
        val radios = FakePublicRadios(on = false)
        val tool = UnrootedRadio(radios)
        assertEquals("mobile data is off", tool.execute(args("name" to "mobile_data", "state" to "get")).message)
        assertEquals(ActionResult.COMPLETED, tool.execute(args("name" to "wifi", "state" to "off")).status)
        assertTrue(radios.opened.isEmpty())
        assertEquals(UnrootedRadio.HANDED_OFF, tool.execute(args("name" to "wifi", "state" to "on")).status)
        assertEquals(listOf(RadioKind.Wifi), radios.opened)
        radios.opens = false
        assertTrue(tool.execute(args("name" to "wifi", "state" to "on")).message.startsWith(RootMessages.NEEDS_ROOT))
        radios.on = null
        assertEquals(ActionResult.FAILED, tool.execute(args("name" to "bluetooth", "state" to "get")).status)
        assertEquals(ActionResult.FAILED, tool.execute(args("name" to "nfc", "state" to "get")).status)
    }

    @Test fun unrootedSettingsPutWritesOnlyTheSystemTableWhenAllowed() = runTest {
        var writes = 0; var allowed = false
        val tool = UnrootedSettingsPut({ writes++; ActionResult.completed() }) { allowed }
        assertTrue(tool.execute(args("table" to "secure", "key" to "k", "value" to "1")).message.startsWith(RootMessages.NEEDS_ROOT))
        assertTrue("Phone setup" in tool.execute(args("table" to "system")).message)
        allowed = true
        assertEquals(ActionResult.COMPLETED, tool.execute(args("table" to "system")).status); assertEquals(1, writes)
    }

    @Test fun aSourceFileIsReadDirectlyFirstAndThroughRootOnlyOnARootedPhone() = runTest {
        var rootReads = 0
        val root = FakeRootAccess(rooted = false)
        val stage = StageSourceFile(direct = { if (it == "mine") byteArrayOf(1) else null }, viaRoot = { rootReads++; byteArrayOf(2) }, root = root)
        assertEquals(1, stage("mine")!!.single().toInt()); assertNull(stage("theirs")); assertEquals(0, rootReads)
        root.rooted = true; root.recheck()
        assertEquals(2, stage("theirs")!!.single().toInt())
    }
}

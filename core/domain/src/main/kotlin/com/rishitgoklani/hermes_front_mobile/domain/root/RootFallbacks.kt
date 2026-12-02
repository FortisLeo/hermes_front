package com.rishitgoklani.hermes_front_mobile.domain.root

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.Diagnostics
import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.CommandRunner
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Port: device health from public Android APIs. Null when a section cannot be read without root. */
fun interface PublicDeviceReport { suspend fun section(name: String): String? }

/** Port: what any app may learn about another one. Null when the package is not installed. */
fun interface PublicPackageInfo { suspend fun summary(pkg: String): String? }

enum class RadioKind(val toolName: String) { Wifi("wifi"), Bluetooth("bluetooth"), MobileData("mobile_data"), Airplane("airplane") }

/** Port: radios as an ordinary app sees them: read, and send the user to the settings page. */
interface PublicRadios {
    /** Null when it cannot be read (missing permission or hardware). */
    suspend fun isOn(radio: RadioKind): Boolean?
    /** Opens the page where the user can switch it; false when no page could be opened. */
    suspend fun openSettings(radio: RadioKind): Boolean
}

private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

/** `system_report` without root. */
class UnrootedSystemReport(private val report: PublicDeviceReport) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult {
        val want = (args["sections"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.filter { it in Diagnostics.SECTIONS }?.ifEmpty { null }
            ?: Diagnostics.DEFAULT_SECTIONS
        val lines = want.map { report.section(it) ?: "$it: not available without root" }
        return ActionResult.completed(lines.joinToString("\n"))
    }
}

/** `package_info` without root. */
class UnrootedPackageInfo(private val packages: PublicPackageInfo) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult {
        val pkg = args.text("package")
        if (!Diagnostics.validPackage(pkg)) return ActionResult.failed("A valid package name is required")
        return packages.summary(pkg!!)?.let { ActionResult.completed(it) } ?: ActionResult.failed("$pkg is not installed")
    }
}

/** `device_logs` without root: logcat run as the app shows only the app's own lines. */
class UnrootedDeviceLogs(private val runner: CommandRunner) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult {
        val kind = args.text("kind").orEmpty()
        if (kind == "kernel") return RootMessages.needsRoot("Kernel logs are only readable as root.")
        val cmd = Diagnostics.logCommand(kind, args.text("lines")?.toIntOrNull() ?: 20) ?: return ActionResult.failed("kind must be crash, errors, recent or kernel")
        val r = runner.run(cmd, root = false)
        if (r.exitCode != 0 && r.stdout.isBlank()) return ActionResult.failed("Logs could not be read")
        return ActionResult.completed("Without root only Deskbot's own log lines are visible.\n" + r.stdout.trim().ifBlank { "No log lines" }.take(6000))
    }
}

/** `radio` without root: reads, and hands switching to the user. */
class UnrootedRadio(private val radios: PublicRadios) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult {
        val radio = RadioKind.entries.firstOrNull { it.toolName == args.text("name") } ?: return ActionResult.failed("name must be wifi, bluetooth, mobile_data or airplane")
        val state = args.text("state")
        if (state != "get" && state != "on" && state != "off") return ActionResult.failed("state must be get, on or off")
        val now = radios.isOn(radio)
        val label = radio.toolName.replace('_', ' ')
        if (state == "get") return now?.let { ActionResult.completed("$label is ${if (it) "on" else "off"}") } ?: ActionResult.failed("$label cannot be read on this phone")
        if (now == (state == "on")) return ActionResult.completed("$label is already $state")
        return if (radios.openSettings(radio)) ActionResult(HANDED_OFF, "This phone is not rooted, so I cannot switch $label myself. I opened its settings: turn it $state there.")
        else RootMessages.needsRoot("Switching $label is only possible as root.")
    }

    companion object { const val HANDED_OFF = "handed_off" }
}

/** `settings_put` without root: only the system table, and only once the user allowed Modify system settings. [write] is the ordinary executor. */
class UnrootedSettingsPut(private val write: ActionExecutor, private val canWriteSystem: () -> Boolean) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult = when {
        args.text("table") != "system" -> RootMessages.needsRoot("Without root only the system settings table can be changed.")
        !canWriteSystem() -> ActionResult.failed("Allow Modify system settings for Deskbot first: open Phone setup in the app.")
        else -> write.execute(args)
    }
}

/** Reads a file another tool names: directly when the app may, else through root (copying it into the app first). */
class StageSourceFile(
    private val direct: suspend (String) -> ByteArray?,
    private val viaRoot: suspend (String) -> ByteArray?,
    private val root: RootAccess,
) {
    suspend operator fun invoke(path: String): ByteArray? = direct(path) ?: if (root.isRooted()) viaRoot(path) else null
}

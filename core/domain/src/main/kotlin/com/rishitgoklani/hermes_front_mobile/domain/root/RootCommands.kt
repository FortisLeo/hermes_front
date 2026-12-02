package com.rishitgoklani.hermes_front_mobile.domain.root

import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.CommandResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.CommandRunner

/** The ordinary way to ask for root: `id -u` as root answers 0. */
class ShellRootProbe(private val runner: CommandRunner) : RootProbe {
    override suspend fun probe(): Boolean = runner.run("id -u", root = true).let { it.exitCode == 0 && it.stdout.trim() == "0" }
}

/** Decorator: on a phone without root, a root command never starts `su` (no prompts, no hangs); it fails at once and says why. */
class RootGatedCommandRunner(private val delegate: CommandRunner, private val access: RootAccess) : CommandRunner {
    override suspend fun run(command: String, root: Boolean): CommandResult =
        if (root && !access.isRooted()) CommandResult(EXIT_NO_ROOT, "", RootMessages.NEEDS_ROOT) else delegate.run(command, root)

    companion object { /** Shell convention for "not permitted to execute". */ const val EXIT_NO_ROOT = 126 }
}

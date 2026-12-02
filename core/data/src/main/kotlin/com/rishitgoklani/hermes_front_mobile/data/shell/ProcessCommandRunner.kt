package com.rishitgoklani.hermes_front_mobile.data.shell

import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.CommandResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.CommandRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Runs commands through `sh -c` (or `su -c` for root) with a hard timeout. [shell]/[su] are injectable for tests. */
class ProcessCommandRunner(
    private val timeoutSeconds: Long = 30,
    private val shell: List<String> = listOf("sh", "-c"),
    private val su: List<String> = listOf("su", "--mount-master", "-c"),
) : CommandRunner {
    override suspend fun run(command: String, root: Boolean): CommandResult = withContext(Dispatchers.IO) {
        val process = try {
            ProcessBuilder((if (root) su else shell) + command).start()
        } catch (e: java.io.IOException) {
            return@withContext CommandResult(127, "", e.message ?: "cannot start process")
        }
        coroutineScope {
            // A killed command can leave children holding the pipes; closing the streams then ends these reads.
            val out = async { runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("") }
            val err = async { runCatching { process.errorStream.bufferedReader().readText() }.getOrDefault("") }
            // The timed waitFor: a plain waitFor() blocks its thread and cannot be cancelled by a coroutine timeout.
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                runCatching { process.inputStream.close() }; runCatching { process.errorStream.close() }
                CommandResult(124, out.await(), "timed out after ${timeoutSeconds}s")
            } else CommandResult(process.exitValue(), out.await(), err.await())
        }
    }
}

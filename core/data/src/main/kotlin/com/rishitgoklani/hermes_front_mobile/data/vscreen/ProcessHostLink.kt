package com.rishitgoklani.hermes_front_mobile.data.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HostLauncher
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HostLink
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HostProtocol
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VScreenException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.concurrent.thread

/** A host process seen through its stdin and stdout. Closing the pipe makes the host destroy its display and exit. */
class ProcessHostLink private constructor(private val process: Process, private val lines: Channel<String>) : HostLink {
    private val input = process.outputStream.bufferedWriter()

    override suspend fun exchange(line: String, timeoutMs: Long): String {
        withContext(Dispatchers.IO) { input.write(line); input.write("\n"); input.flush() }
        return withTimeout(timeoutMs) {
            var reply = lines.receive()
            while (!reply.startsWith("{")) reply = lines.receive()   // runtime warnings are not replies
            reply
        }
    }

    override fun close() {
        runCatching { input.close() }
        thread(isDaemon = true, name = "vscreen-reap") {
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    companion object {
        /** Starts [command] and waits for the host's ready line. */
        suspend fun start(command: List<String>, readyTimeoutMs: Long = 15_000): ProcessHostLink {
            val process = withContext(Dispatchers.IO) { ProcessBuilder(command).redirectErrorStream(false).start() }
            val lines = Channel<String>(Channel.UNLIMITED)
            thread(isDaemon = true, name = "vscreen-out") {
                runCatching { process.inputStream.bufferedReader().forEachLine { lines.trySend(it) } }
                lines.close()
            }
            thread(isDaemon = true, name = "vscreen-err") { runCatching { process.errorStream.bufferedReader().forEachLine { } } }
            val link = ProcessHostLink(process, lines)
            try {
                withTimeout(readyTimeoutMs) { while (lines.receive().trim() != HostProtocol.READY) Unit }
            } catch (e: Exception) {
                link.close()
                if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                throw IOException("the screen host did not start")
            }
            return link
        }
    }
}

/**
 * Starts the screen host with root. First as the shell user (the identity `am` and screen mirroring tools use, less than root); if the
 * root manager does not allow switching user, as root itself.
 */
class SuHostLauncher(
    private val apkPath: () -> String,
    private val hostClass: String,
    private val users: List<List<String>> = listOf(listOf("su", "2000", "-c"), listOf("su", "-c")),
    private val sdk: () -> Int = { android.os.Build.VERSION.SDK_INT },
) : HostLauncher {
    fun command(prefix: List<String>): List<String> =
        prefix + "CLASSPATH='${apkPath().replace("'", "")}' exec app_process /system/bin --nice-name=deskbot-vscreen $hostClass"

    override suspend fun launch(): HostLink {
        if (sdk() < MIN_SDK) throw VScreenException("The virtual screen needs Android 13 or newer.")
        for (prefix in users) {
            try { return ProcessHostLink.start(command(prefix)) } catch (e: CancellationException) { throw e } catch (e: IOException) { continue }
        }
        throw VScreenException("I could not start the virtual screen with root.")
    }

    companion object { const val MIN_SDK = 33 }
}

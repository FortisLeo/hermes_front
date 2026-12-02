package com.rishitgoklani.hermes_front_mobile.data.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HostProtocol
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VScreenException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The pipe to a host, tried with small shell scripts standing in for the host process. */
class ProcessHostLinkTest {
    private fun sh(script: String) = listOf("sh", "-c", script)
    private val echo = "echo 'WARNING: linker noise'; echo ${HostProtocol.READY}; while read line; do echo 'W/runtime: noise'; echo \"\$line\"; done"

    @Test fun waitsForTheReadyLineAndSkipsNoise() = runBlocking {
        val link = ProcessHostLink.start(sh(echo))
        assertEquals("""{"id":1}""", link.exchange("""{"id":1}""", 5_000))
        assertEquals("""{"id":2}""", link.exchange("""{"id":2}""", 5_000))
        link.close()
    }

    @Test(expected = IOException::class) fun aHostThatExitsBeforeReadyIsAStartFailure() { runBlocking { ProcessHostLink.start(sh("exit 1")) } }

    @Test(expected = IOException::class) fun aSilentHostTimesOut() { runBlocking { ProcessHostLink.start(sh("sleep 5"), readyTimeoutMs = 200) } }

    @Test fun triesTheShellUserThenRoot() = runBlocking {
        val launcher = SuHostLauncher({ "/data/app/base.apk" }, "a.Main", users = listOf(sh("exit 13"), sh(echo)), sdk = { 36 })
        // The class path command is appended as one more argument ($0 to these scripts).
        val link = launcher.launch()
        assertEquals("{}", link.exchange("{}", 5_000))
        link.close()
    }

    @Test fun theCommandNamesTheApkAndClass() {
        val command = SuHostLauncher({ "/data/app/x'y/base.apk" }, "a.Main").command(listOf("su", "2000", "-c"))
        assertEquals(listOf("su", "2000", "-c", "CLASSPATH='/data/app/xy/base.apk' exec app_process /system/bin --nice-name=deskbot-vscreen a.Main"), command)
    }

    @Test fun saysWhyWhenItCannotStart() = runBlocking {
        val none = runCatching { SuHostLauncher({ "a" }, "b", users = listOf(sh("exit 1")), sdk = { 36 }).launch() }.exceptionOrNull() as VScreenException
        assertTrue(none.message!!.contains("root"))
        val old = runCatching { SuHostLauncher({ "a" }, "b", sdk = { 31 }).launch() }.exceptionOrNull() as VScreenException
        assertTrue(old.message!!.contains("Android 13"))
    }
}

package com.rishitgoklani.hermes_front_mobile.domain.root

import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.CommandResult
import com.rishitgoklani.hermes_front_mobile.testing.FakeCommandRunner
import com.rishitgoklani.hermes_front_mobile.testing.FakeRootAccess
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootAccessTest {
    private var probes = 0
    private var answer = false
    private val access = CachedRootAccess { probes++; delay(10); answer }

    @Test fun probesOnceAndCachesEvenWhenAskedTogether() = runTest {
        assertEquals(RootStatus.Unknown, access.status.value)
        answer = true
        assertTrue(listOf(async { access.isRooted() }, async { access.isRooted() }, async { access.isRooted() }).awaitAll().all { it })
        access.isRooted()
        assertEquals(1, probes); assertEquals(RootStatus.Rooted, access.status.value)
    }

    @Test fun recheckAsksAgain() = runTest {
        assertFalse(access.isRooted())
        answer = true
        assertFalse(access.isRooted())
        assertTrue(access.recheck()); assertTrue(access.isRooted()); assertEquals(2, probes)
    }

    @Test fun aFailingProbeMeansNotRooted() = runTest {
        val broken = CachedRootAccess { error("no su") }
        assertFalse(broken.isRooted()); assertEquals(RootStatus.NotRooted, broken.status.value)
    }

    @Test fun shellProbeWantsUidZeroFromARootShell() = runTest {
        val ok = FakeCommandRunner(CommandResult(0, "0\n"))
        assertTrue(ShellRootProbe(ok).probe()); assertEquals(listOf("id -u" to true), ok.calls)
        assertFalse(ShellRootProbe(FakeCommandRunner(CommandResult(0, "10234"))).probe())
        assertFalse(ShellRootProbe(FakeCommandRunner(CommandResult(127, "", "su: not found"))).probe())
    }

    @Test fun withoutRootARootCommandNeverReachesTheShell() = runTest {
        val real = FakeCommandRunner()
        val r = RootGatedCommandRunner(real, FakeRootAccess(rooted = false)).run("svc wifi enable", root = true)
        assertEquals(RootGatedCommandRunner.EXIT_NO_ROOT, r.exitCode); assertEquals(RootMessages.NEEDS_ROOT, r.stderr); assertTrue(real.calls.isEmpty())
    }

    @Test fun unprivilegedAndRootedCommandsPassThrough() = runTest {
        val real = FakeCommandRunner()
        RootGatedCommandRunner(real, FakeRootAccess(rooted = false)).run("ls", root = false)
        RootGatedCommandRunner(real, FakeRootAccess(rooted = true)).run("id", root = true)
        assertEquals(listOf("ls" to false, "id" to true), real.calls)
    }
}

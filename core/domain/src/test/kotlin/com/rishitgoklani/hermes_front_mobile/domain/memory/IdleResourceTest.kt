package com.rishitgoklani.hermes_front_mobile.domain.memory

import com.rishitgoklani.hermes_front_mobile.testing.FakeCloseable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IdleResourceTest {
    private val made = mutableListOf<FakeCloseable>()
    private fun make() = FakeCloseable(made.size).also { made += it }

    @Test fun createdOnFirstUseAndSharedAfterwards() = runTest {
        val r = IdleResource(backgroundScope) { make() }
        assertFalse(r.isOpen)
        val a = r.use { it }; val b = r.use { it }
        assertSame(a, b); assertEquals(1, made.size); assertTrue(r.isOpen)
    }

    @Test fun closesAfterTheIdleTimeAndReopensOnTheNextUse() = runTest {
        val r = IdleResource(backgroundScope, idleMs = 60_000) { make() }
        r.use { }
        advanceTimeBy(59_000); runCurrent(); assertFalse(made[0].closed)
        advanceTimeBy(2_000); runCurrent(); assertTrue(made[0].closed); assertFalse(r.isOpen)
        r.use { }; assertEquals(2, made.size)
    }

    @Test fun aNewUseCancelsThePendingIdleClose() = runTest {
        val r = IdleResource(backgroundScope, idleMs = 60_000) { make() }
        r.use { }; advanceTimeBy(50_000)
        r.use { }; advanceTimeBy(50_000); runCurrent()
        assertFalse(made[0].closed); assertEquals(1, made.size)
    }

    @Test fun neverClosedWhileInUse() = runTest {
        val r = IdleResource(backgroundScope, idleMs = 1_000) { make() }
        val inside = CompletableDeferred<Unit>(); val leave = CompletableDeferred<Unit>()
        val job = async { r.use { inside.complete(Unit); leave.await() } }
        inside.await()
        assertFalse(r.release()); r.trim(MemoryPressure.Critical); advanceTimeBy(5_000); runCurrent()
        assertFalse(made[0].closed)
        leave.complete(Unit); job.await()
        assertTrue(r.release()); assertTrue(made[0].closed)
    }

    @Test fun withoutAnIdleTimeItStaysOpenUntilReleased() = runTest {
        val r = IdleResource(backgroundScope) { make() }
        r.use { }; advanceTimeBy(24 * 3_600_000L); runCurrent()
        assertTrue(r.isOpen)
        assertTrue(r.release()); assertFalse(r.release())
    }

    @Test fun trimClosesOnlyWhenThePolicyAgrees() = runTest {
        val r = IdleResource(backgroundScope, closeOn = { it >= MemoryPressure.Background }) { make() }
        r.use { }
        r.trim(MemoryPressure.UiHidden); runCurrent(); assertTrue(r.isOpen)
        r.trim(MemoryPressure.Background); runCurrent(); assertFalse(r.isOpen); assertTrue(made[0].closed)
    }

    @Test fun aFailedCreateLeavesItClosedAndUsable() = runTest {
        var fail = true
        val r = IdleResource(backgroundScope) { if (fail) error("no model") else make() }
        assertTrue(runCatching { r.use { } }.isFailure); assertFalse(r.isOpen)
        fail = false
        r.use { }; assertTrue(r.isOpen)
        assertTrue(r.release())   // the failed attempt did not leave a phantom user behind
    }
}

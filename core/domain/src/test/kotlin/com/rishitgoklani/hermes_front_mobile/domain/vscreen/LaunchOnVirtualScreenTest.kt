package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.testing.FakeAppResolver.Companion.SETTINGS
import com.rishitgoklani.hermes_front_mobile.testing.FakeVirtualScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchOnVirtualScreenTest {
    private val phone = FakeVirtualScreen()
    private val launch = LaunchOnVirtualScreen(phone)

    private suspend fun open(app: AppTarget = SETTINGS) = runCatching { launch(phone.display() ?: phone.create(), app) }
    private fun Result<Unit>.why() = (exceptionOrNull() as VScreenException).message!!

    @Test fun opensANewTaskOnTheVirtualDisplayAndLeavesTheUsersCopyAlone() = runTest {
        phone.taskList += VTask(5, 0, SETTINGS.packageName, visible = false)
        assertTrue(open().isSuccess)
        assertEquals(listOf(0, phone.display()!!.id), phone.taskList.map { it.displayId })
        assertTrue(phone.moved.isEmpty() && phone.removed.isEmpty())
    }

    @Test fun refusesAnAppTheUserIsLookingAt() = runTest {
        phone.taskList += VTask(5, 0, SETTINGS.packageName, visible = true)
        assertTrue(open().why().contains("open on your screen"))
        assertTrue(phone.launched.isEmpty())
    }

    @Test fun refusesASingleInstanceAppThatAlreadyHasATaskElsewhere() = runTest {
        phone.taskList += VTask(5, 0, SETTINGS.packageName, visible = false)
        assertTrue(open(SETTINGS.copy(singleInstance = true)).why().contains("only run once"))
        assertTrue(phone.launched.isEmpty())
    }

    @Test fun putsTheUsersTaskBackWhenTheSystemMovedIt() = runTest {
        phone.taskList += VTask(5, 0, SETTINGS.packageName, visible = false)
        phone.onLaunch = { _ -> taskList.replaceAll { it.copy(displayId = display()!!.id) }; null }
        assertTrue(open().why().contains("put it back"))
        assertEquals(listOf(5 to 0), phone.moved)
    }

    @Test fun removesACopyThatLandedOnTheUsersScreenAndNeverCountsItAsOpened() = runTest {
        phone.onLaunch = { _ -> taskList += VTask(77, 0, SETTINGS.packageName, true); null }
        assertTrue(open().why().contains("on your screen"))
        assertEquals(listOf(77), phone.removed)
    }

    @Test fun aRefusalBySystemFailsWithoutAnySecondTry() = runTest {
        phone.onLaunch = { _ -> "SecurityException: Permission Denial" }
        assertTrue(open().why().contains("would not open"))
        assertEquals(1, phone.launched.size)
    }

    @Test fun failsWhenNothingAppears() = runTest {
        phone.onLaunch = { _ -> null }
        assertTrue(open().why().contains("did not appear"))
    }
}

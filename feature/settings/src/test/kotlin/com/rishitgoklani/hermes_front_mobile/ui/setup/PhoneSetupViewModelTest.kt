package com.rishitgoklani.hermes_front_mobile.ui.setup

import com.rishitgoklani.hermes_front_mobile.domain.root.RootStatus
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessItem
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessState
import com.rishitgoklani.hermes_front_mobile.testing.FakePhoneAccess
import com.rishitgoklani.hermes_front_mobile.testing.FakeRootAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneSetupViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private val phone = FakePhoneAccess(mutableMapOf(AccessItem.AllFiles to AccessState.NotNeeded))
    private val root = FakeRootAccess(rooted = false, known = false)

    @Test fun listsWhatAppliesToThisPhoneAndProbesRoot() {
        val s = PhoneSetupViewModel(phone, root).state.value
        assertTrue(s.items.none { it.item == AccessItem.AllFiles })
        assertTrue(s.items.any { it.item == AccessItem.Accessibility && it.state == AccessState.Missing })
        assertEquals(RootStatus.NotRooted, s.root)
    }

    @Test fun refreshShowsWhatTheUserGrantedMeanwhile() {
        val vm = PhoneSetupViewModel(phone, root)
        phone.states[AccessItem.Overlay] = AccessState.Granted
        vm.refresh()
        assertEquals(AccessState.Granted, vm.state.value.items.first { it.item == AccessItem.Overlay }.state)
    }

    @Test fun permissionsAskTheDialogAndSpecialAccessOpensItsPage() {
        val vm = PhoneSetupViewModel(phone, root); val asked = mutableListOf<String>()
        vm.allow(AccessItem.Microphone) { asked += it }
        vm.allow(AccessItem.Accessibility) { asked += it }
        assertEquals(listOf("permission.Microphone"), asked); assertEquals(listOf(AccessItem.Accessibility), phone.opened)
    }

    @Test fun saysSoWhenNoPageCanBeOpened() {
        phone.canOpen = false
        val vm = PhoneSetupViewModel(phone, root)
        vm.allow(AccessItem.UsageAccess) {}
        assertTrue("Usage access" in vm.state.value.message)
        vm.openAppInfo(); assertTrue("Android Settings" in vm.state.value.message)
        vm.refresh(); assertEquals("", vm.state.value.message)
    }

    @Test fun rootCanBeCheckedAgain() {
        val vm = PhoneSetupViewModel(phone, root)
        root.rooted = true; vm.recheckRoot()
        assertEquals(RootStatus.Rooted, vm.state.value.root); assertFalse(vm.state.value.checkingRoot); assertEquals(1, root.rechecks)
        assertTrue("rooted" in rootLine(vm.state.value))
    }
}

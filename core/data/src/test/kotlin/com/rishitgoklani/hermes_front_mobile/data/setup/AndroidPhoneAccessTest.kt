package com.rishitgoklani.hermes_front_mobile.data.setup

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.rishitgoklani.hermes_front_mobile.data.ui.DeskbotAccessibilityService
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessItem
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessKind
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPhoneAccessTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val access = AndroidPhoneAccess(app)

    @Test fun runtimePermissionStatusFollowsTheGrant() {
        assertEquals(AccessState.Missing, access.state(AccessItem.Microphone))
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertEquals(AccessState.Granted, access.state(AccessItem.Microphone))
    }

    @Test fun aSwitchThisAndroidVersionDoesNotHaveIsNotNeeded() {
        assertEquals(AccessState.NotNeeded, AndroidPhoneAccess(app, sdk = 34).state(AccessItem.LocalNetwork))
        assertEquals(listOf(AndroidPhoneAccess.LOCAL_NETWORK), AndroidPhoneAccess(app, sdk = 37).permissions(AccessItem.LocalNetwork))
        assertEquals(AccessState.NotNeeded, AndroidPhoneAccess(app, sdk = 28).state(AccessItem.AllFiles))
    }

    @Test fun accessibilityIsReadFromTheEnabledServiceList() {
        assertEquals(AccessState.Missing, access.state(AccessItem.Accessibility))
        val mine = ComponentName(app, DeskbotAccessibilityService::class.java)
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "other.app/other.Service:" + mine.flattenToShortString())
        assertEquals(AccessState.Granted, access.state(AccessItem.Accessibility))
    }

    @Test fun everySpecialAccessHasAPageThatOpens() {
        AccessItem.entries.filter { it.kind == AccessKind.SpecialScreen }.forEach { item ->
            assertTrue(item.name, access.open(item))
            assertEquals(item.name, access.page(item).action, shadowOf(app).nextStartedActivity.action)
        }
        assertTrue(access.openAppInfo())
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(app).nextStartedActivity.action)
    }

    @Test fun permissionItemsNameWhatToRequest() {
        AccessItem.entries.filter { it.kind == AccessKind.Permission && access.state(it) != AccessState.NotNeeded }.forEach { assertTrue(it.name, access.permissions(it).isNotEmpty()) }
    }
}

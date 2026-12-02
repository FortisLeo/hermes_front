package com.rishitgoklani.hermes_front_mobile.data.root

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.rishitgoklani.hermes_front_mobile.data.ui.ServiceEnabler
import com.rishitgoklani.hermes_front_mobile.domain.root.RadioKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPublicReadingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun reportsWhatAnyAppMayRead() = runBlocking {
        val r = AndroidDeviceReport(context)
        assertTrue(r.section("memory")!!.startsWith("memory"))
        assertTrue(r.section("uptime")!!.startsWith("uptime"))
        assertTrue(r.section("kernel")!!.startsWith("kernel"))
        assertNull(r.section("cpu"))
    }

    @Test fun packageInfoKnowsItsOwnPackageAndNotAMissingOne() = runBlocking {
        val p = AndroidPackageInfo(context)
        assertTrue(p.summary(context.packageName)!!.startsWith(context.packageName))
        assertNull(p.summary("com.example.not.installed"))
    }

    @Test fun airplaneModeIsReadFromSettings() = runBlocking {
        Settings.Global.putInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 1)
        assertEquals(true, AndroidRadios(context).isOn(RadioKind.Airplane))
    }

    @Test fun noPageIsClaimedWhenAndroidWouldDropIt() = runBlocking {
        assertFalse(AndroidRadios(context) { false }.openSettings(RadioKind.Wifi))
    }

    @Test fun withoutWriteSecureSettingsNothingIsWritten() {
        assertFalse(ServiceEnabler.canSelfEnable(context))
        assertFalse(ServiceEnabler.enableAccessibility(context)); assertFalse(ServiceEnabler.enableNotificationListener(context))
        assertNull(Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES))
    }
}

package com.rishitgoklani.hermes_front_mobile.data.setup

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import com.rishitgoklani.hermes_front_mobile.data.notifications.DeskbotNotificationListener
import com.rishitgoklani.hermes_front_mobile.data.ui.DeskbotAccessibilityService
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessItem
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessKind
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessState
import com.rishitgoklani.hermes_front_mobile.domain.setup.PhoneAccessPort

/** Android's runtime permissions and special-access pages, as a stock phone offers them. */
class AndroidPhoneAccess(private val context: Context, private val sdk: Int = Build.VERSION.SDK_INT) : PhoneAccessPort {

    override fun permissions(item: AccessItem): List<String> = when (item) {
        AccessItem.Microphone -> listOf(Manifest.permission.RECORD_AUDIO)
        AccessItem.Camera -> listOf(Manifest.permission.CAMERA)
        AccessItem.Notifications -> if (sdk >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        AccessItem.LocalNetwork -> if (sdk >= 37) listOf(LOCAL_NETWORK) else emptyList()
        AccessItem.Location -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        AccessItem.Contacts -> listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        AccessItem.Calendar -> listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        AccessItem.Sms -> listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
        AccessItem.CallLog -> listOf(Manifest.permission.READ_CALL_LOG)
        AccessItem.NearbyDevices -> buildList {
            if (sdk >= 31) { add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_SCAN) }
            if (sdk >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        AccessItem.Media -> if (sdk >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO) else emptyList()
        AccessItem.PhysicalActivity -> if (sdk >= 29) listOf(Manifest.permission.ACTIVITY_RECOGNITION) else emptyList()
        else -> emptyList()
    }

    override fun state(item: AccessItem): AccessState {
        if (item.kind == AccessKind.Permission) {
            val needed = permissions(item)
            return if (needed.isEmpty()) AccessState.NotNeeded
            else granted(needed.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
        }
        return when (item) {
            AccessItem.Accessibility -> granted(listedIn(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, DeskbotAccessibilityService::class.java))
            AccessItem.NotificationAccess -> granted(listedIn("enabled_notification_listeners", DeskbotNotificationListener::class.java))
            AccessItem.Overlay -> granted(Settings.canDrawOverlays(context))
            AccessItem.BatteryOptimisation -> granted(context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName))
            AccessItem.UsageAccess -> granted(usageAllowed())
            AccessItem.WriteSettings -> granted(Settings.System.canWrite(context))
            AccessItem.DoNotDisturb -> granted(context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted)
            AccessItem.AllFiles -> if (sdk >= 30) granted(runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)) else AccessState.NotNeeded
            else -> AccessState.NotNeeded
        }
    }

    override fun open(item: AccessItem): Boolean = start(page(item))

    override fun openAppInfo(): Boolean = start(appPage(Settings.ACTION_APPLICATION_DETAILS_SETTINGS))

    @SuppressLint("BatteryLife", "InlinedApi")
    internal fun page(item: AccessItem): Intent = when (item) {
        AccessItem.Accessibility -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        AccessItem.NotificationAccess -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        AccessItem.Overlay -> appPage(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        AccessItem.BatteryOptimisation -> appPage(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        AccessItem.UsageAccess -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        AccessItem.WriteSettings -> appPage(Settings.ACTION_MANAGE_WRITE_SETTINGS)
        AccessItem.DoNotDisturb -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        AccessItem.AllFiles -> appPage(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
        else -> appPage(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private fun appPage(action: String) = Intent(action, Uri.parse("package:${context.packageName}"))
    private fun start(intent: Intent): Boolean = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    private fun granted(yes: Boolean) = if (yes) AccessState.Granted else AccessState.Missing

    /** The setting is a colon-separated list of components, written either in full or in the short ".Class" form. */
    private fun listedIn(setting: String, service: Class<*>): Boolean {
        val mine = ComponentName(context, service)
        return Settings.Secure.getString(context.contentResolver, setting).orEmpty().split(':').any { ComponentName.unflattenFromString(it) == mine }
    }

    @Suppress("DEPRECATION")
    private fun usageAllowed(): Boolean = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (sdk >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    companion object { const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK" }
}

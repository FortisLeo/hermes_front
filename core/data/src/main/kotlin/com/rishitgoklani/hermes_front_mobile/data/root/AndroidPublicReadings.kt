package com.rishitgoklani.hermes_front_mobile.data.root

import android.app.ActivityManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyManager
import com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.Diagnostics
import com.rishitgoklani.hermes_front_mobile.domain.root.PublicDeviceReport
import com.rishitgoklani.hermes_front_mobile.domain.root.PublicPackageInfo
import com.rishitgoklani.hermes_front_mobile.domain.root.PublicRadios
import com.rishitgoklani.hermes_front_mobile.domain.root.RadioKind

/** Device health from APIs any app may call, formatted by the same summaries the root report uses. */
class AndroidDeviceReport(private val context: Context) : PublicDeviceReport {
    override suspend fun section(name: String): String? = runCatching {
        when (name) {
            "memory" -> {
                val m = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
                Diagnostics.summarize("memory", "MemTotal: ${m.totalMem / 1024} kB\nMemAvailable: ${m.availMem / 1024} kB")
            }
            "storage" -> {
                val s = StatFs(Environment.getDataDirectory().path)
                val total = s.totalBytes / 1024; val free = s.availableBytes / 1024; val used = total - free
                Diagnostics.summarize("storage", "data $total $used $free ${if (total > 0) used * 100 / total else 0}%")
            }
            "uptime" -> Diagnostics.summarize("uptime", "${SystemClock.elapsedRealtime() / 1000.0} 0")
            "thermal" -> {
                val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val tenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
                if (tenths <= 0) null else "battery temperature: %.1f C".format(tenths / 10.0)
            }
            "kernel" -> "kernel: ${System.getProperty("os.version").orEmpty()} | ${Build.FINGERPRINT}"
            else -> null
        }
    }.getOrNull()
}

/** What the package manager tells any app about another one. */
class AndroidPackageInfo(private val context: Context) : PublicPackageInfo {
    override suspend fun summary(pkg: String): String? {
        val info = runCatching { context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull() ?: return null
        val flags = info.requestedPermissionsFlags
        val granted = flags?.count { it and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 } ?: 0
        val enabled = info.applicationInfo?.enabled != false
        return "$pkg ${info.versionName.orEmpty()}, ${if (enabled) "enabled" else "disabled"}, $granted permissions granted"
    }
}

/**
 * Radios without root. [canOpenPages] says whether Android will let the app bring up a settings page right now (it silently drops the
 * request from the background without the overlay permission), so the model is never told a page opened when it could not.
 */
class AndroidRadios(private val context: Context, private val canOpenPages: () -> Boolean = { true }) : PublicRadios {
    override suspend fun isOn(radio: RadioKind): Boolean? = runCatching {
        when (radio) {
            RadioKind.Wifi -> context.applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled
            RadioKind.Bluetooth -> context.getSystemService(BluetoothManager::class.java).adapter?.isEnabled
            RadioKind.MobileData -> if (Build.VERSION.SDK_INT >= 26) context.getSystemService(TelephonyManager::class.java).isDataEnabled else null
            RadioKind.Airplane -> Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        }
    }.getOrNull()

    override suspend fun openSettings(radio: RadioKind): Boolean = canOpenPages() && runCatching {
        context.startActivity(Intent(page(radio)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    }.getOrDefault(false)

    internal fun page(radio: RadioKind): String = when (radio) {
        RadioKind.Wifi -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
        RadioKind.Bluetooth -> Settings.ACTION_BLUETOOTH_SETTINGS
        RadioKind.MobileData -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS
        RadioKind.Airplane -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
    }
}

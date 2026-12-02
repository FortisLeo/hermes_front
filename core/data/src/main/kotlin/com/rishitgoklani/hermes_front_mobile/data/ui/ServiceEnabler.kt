package com.rishitgoklani.hermes_front_mobile.data.ui

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

/**
 * Turns our accessibility / notification-listener services on through secure settings, only where the app was given WRITE_SECURE_SETTINGS
 * (root or adb, see scripts/grant_all.sh). Without it nothing is written: the user turns the services on from Phone setup.
 */
object ServiceEnabler {
    fun canSelfEnable(context: Context): Boolean = context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun enableAccessibility(context: Context): Boolean = canSelfEnable(context) && runCatching {
        val component = ComponentName(context, DeskbotAccessibilityService::class.java).flattenToString()
        val resolver = context.contentResolver
        val current = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        if (!ComponentList.contains(current, component)) {
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, ComponentList.add(current, component))
        }
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        true
    }.getOrDefault(false)

    fun enableNotificationListener(context: Context): Boolean = canSelfEnable(context) && runCatching {
        val component = ComponentName(context, com.rishitgoklani.hermes_front_mobile.data.notifications.DeskbotNotificationListener::class.java).flattenToString()
        val resolver = context.contentResolver
        val current = Settings.Secure.getString(resolver, "enabled_notification_listeners")
        if (!ComponentList.contains(current, component)) Settings.Secure.putString(resolver, "enabled_notification_listeners", ComponentList.add(current, component))
        true
    }.getOrDefault(false)
}

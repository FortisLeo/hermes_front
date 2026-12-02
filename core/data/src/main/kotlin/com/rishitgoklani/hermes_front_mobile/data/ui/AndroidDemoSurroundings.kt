package com.rishitgoklani.hermes_front_mobile.data.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.rishitgoklani.hermes_front_mobile.domain.macro.DemoSurroundings

/** The packages that are not part of a taught task on this phone: the launchers, the system bars and the current keyboard. */
fun androidDemoSurroundings(context: Context): DemoSurroundings {
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val launchers = context.packageManager.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.toSet()
    val keyboard = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
    return DemoSurroundings(context.packageName, launchers, setOfNotNull("com.android.systemui", keyboard))
}

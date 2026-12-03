package com.rishitgoklani.hermes_front_mobile.data.vscreen

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import com.rishitgoklani.hermes_front_mobile.data.capabilities.AppMatcher
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.AppResolver
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.AppTarget

/** Finds a launcher app by label or package, with the same matching as `app_open`. */
class AndroidAppResolver(private val context: Context) : AppResolver {
    override suspend fun resolve(nameOrPackage: String): AppTarget? {
        val pm = context.packageManager
        val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .associate { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        val pkg = AppMatcher.match(nameOrPackage, launchable) ?: return null
        val component = pm.getLaunchIntentForPackage(pkg)?.component ?: return null
        val info = try { pm.getActivityInfo(component, 0) } catch (e: PackageManager.NameNotFoundException) { return null }
        return AppTarget(launchable.getValue(pkg), pkg, component.flattenToString(), singleInstance = info.launchMode >= ActivityInfo.LAUNCH_SINGLE_TASK)
    }
}
